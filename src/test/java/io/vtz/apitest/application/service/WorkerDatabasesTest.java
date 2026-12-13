package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.WorkerDatabasePort;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
class WorkerDatabasesTest {
    private static final List<LogicalDatabase> DATABASES = List.of(
            new LogicalDatabase("orders", List.of(Path.of("orders.sql"))),
            new LogicalDatabase("billing", List.of(Path.of("billing.sql"))));

    private final List<String> calls = new CopyOnWriteArrayList<>();
    private IllegalStateException replicaFailure;
    private final WorkerDatabasePort port = new WorkerDatabasePort() {
        @Override
        public void provision(LogicalDatabase database, DatabaseNames names) {
            calls.add("provision " + database.name() + " " + names.template(database.name()) + " " + names.physical(database.name()));
        }

        @Override
        public void awaitReplica() {
            calls.add("await replica");
            if (replicaFailure != null) {
                throw replicaFailure;
            }
        }

        @Override
        public void drop(String workerName) {
            calls.add("drop " + workerName);
        }

        @Override
        public void close() {
            calls.add("close");
        }
    };

    @Test
    void prepareProvisionsEachLogicalDatabaseFromItsTemplateThenWaitsForTheReplicaOnce() {
        workerDatabases(3).prepare();

        assertEquals(3, calls.size());
        assertEquals(Set.of(
                "provision orders orders_tpl orders_w3",
                "provision billing billing_tpl billing_w3"), Set.copyOf(calls.subList(0, 2)));
        assertEquals("await replica", calls.get(2));
    }

    @Test
    void prepareWithNothingToProvisionWaitsForNothing() {
        new WorkerDatabases(port, new DatabaseNames(List.of(), 3), List.of()).prepare();

        assertEquals(List.of(), calls);
    }

    @Test
    void prepareWithSingleDatabaseRunsDirectlyOnCallingThread() {
        AtomicReference<Thread> provisionThread = new AtomicReference<>();
        WorkerDatabasePort singlePort = new WorkerDatabasePort() {
            @Override
            public void provision(LogicalDatabase database, DatabaseNames names) {
                provisionThread.set(Thread.currentThread());
                calls.add("provision " + database.name());
            }

            @Override
            public void awaitReplica() {
                calls.add("await replica");
            }

            @Override
            public void drop(String workerName) {
            }

            @Override
            public void close() {
            }
        };

        new WorkerDatabases(singlePort, new DatabaseNames(List.of("orders"), 3), List.of(DATABASES.getFirst())).prepare();

        assertSame(Thread.currentThread(), provisionThread.get());
        assertEquals(List.of("provision orders", "await replica"), calls);
    }

    @Test
    void prepareProvisionsMultipleIndependentDatabasesConcurrentlyBeforeWaitingForReplica() {
        List<LogicalDatabase> threeDatabases = List.of(
                new LogicalDatabase("orders", List.of(Path.of("orders.sql"))),
                new LogicalDatabase("billing", List.of(Path.of("billing.sql"))),
                new LogicalDatabase("inventory", List.of(Path.of("inventory.sql"))));
        CountDownLatch allEntered = new CountDownLatch(3);
        WorkerDatabasePort parallelPort = new WorkerDatabasePort() {
            @Override
            public void provision(LogicalDatabase database, DatabaseNames names) {
                allEntered.countDown();
                try {
                    assertTrue(allEntered.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                calls.add("provision " + database.name());
            }

            @Override
            public void awaitReplica() {
                calls.add("await replica");
            }

            @Override
            public void drop(String workerName) {
            }

            @Override
            public void close() {
            }
        };

        new WorkerDatabases(
                parallelPort,
                new DatabaseNames(List.of("orders", "billing", "inventory"), 3),
                threeDatabases).prepare();

        assertEquals(4, calls.size());
        assertEquals(Set.of("provision orders", "provision billing", "provision inventory"),
                Set.copyOf(calls.subList(0, 3)));
        assertEquals("await replica", calls.get(3));
    }

    @Test
    void prepareOrdersDependentDatabasesWhileRunningIndependentOnesInParallel(@TempDir Path tempDir) throws IOException {
        Path ordersSql = Files.writeString(tempDir.resolve("orders.sql"),
                "CREATE TABLE items (id INT PRIMARY KEY);\n");
        Path billingSql = Files.writeString(tempDir.resolve("billing.sql"),
                "CREATE VIEW v AS SELECT id FROM orders.items;\n");
        Path inventorySql = Files.writeString(tempDir.resolve("inventory.sql"),
                "CREATE TABLE stock (id INT PRIMARY KEY);\n");
        List<LogicalDatabase> databases = List.of(
                new LogicalDatabase("orders", List.of(ordersSql)),
                new LogicalDatabase("billing", List.of(billingSql)),
                new LogicalDatabase("inventory", List.of(inventorySql)));
        CountDownLatch independentStarted = new CountDownLatch(2);
        AtomicBoolean ordersFinished = new AtomicBoolean(false);
        AtomicBoolean billingSawOrdersFinished = new AtomicBoolean(false);
        WorkerDatabasePort depPort = new WorkerDatabasePort() {
            @Override
            public void provision(LogicalDatabase database, DatabaseNames names) {
                if (database.name().equals("orders") || database.name().equals("inventory")) {
                    independentStarted.countDown();
                    try {
                        assertTrue(independentStarted.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                    if (database.name().equals("orders")) {
                        ordersFinished.set(true);
                    }
                } else if (database.name().equals("billing")) {
                    billingSawOrdersFinished.set(ordersFinished.get());
                }
                calls.add("provision " + database.name());
            }

            @Override
            public void awaitReplica() {
                calls.add("await replica");
            }

            @Override
            public void drop(String workerName) {
            }

            @Override
            public void close() {
            }
        };

        new WorkerDatabases(
                depPort,
                new DatabaseNames(List.of("orders", "billing", "inventory"), 1),
                databases).prepare();

        assertTrue(billingSawOrdersFinished.get());
        assertTrue(calls.indexOf("provision orders") < calls.indexOf("provision billing"));
        assertEquals("await replica", calls.getLast());
    }

    @Test
    void aReplicaFailureReachesTheCaller() {
        replicaFailure = new IllegalStateException("Replication is not running on jdbc:mysql://replica:3306/");

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> workerDatabases(3).prepare());

        assertEquals("Replication is not running on jdbc:mysql://replica:3306/", failure.getMessage());
        assertEquals(3, calls.size());
        assertEquals(Set.of(
                "provision orders orders_tpl orders_w3",
                "provision billing billing_tpl billing_w3"), Set.copyOf(calls.subList(0, 2)));
        assertEquals("await replica", calls.get(2));
    }

    @Test
    void aProvisioningFailureSkipsTheWaitAndJoinsInFlightTasks() {
        CountDownLatch bothStarted = new CountDownLatch(2);
        AtomicBoolean siblingFinished = new AtomicBoolean(false);
        WorkerDatabasePort failing = new WorkerDatabasePort() {
            @Override
            public void provision(LogicalDatabase database, DatabaseNames names) {
                bothStarted.countDown();
                try {
                    bothStarted.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (database.name().equals("orders")) {
                    throw new IllegalStateException("Failed to create " + names.physical(database.name()));
                }
                siblingFinished.set(true);
            }

            @Override
            public void awaitReplica() {
                calls.add("await replica");
            }

            @Override
            public void drop(String workerName) {
            }

            @Override
            public void close() {
            }
        };

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> new WorkerDatabases(
                failing, new DatabaseNames(List.of("orders", "billing"), 3), DATABASES).prepare());

        assertEquals("Failed to create orders_w3", failure.getMessage());
        assertTrue(siblingFinished.get());
        assertEquals(List.of(), calls);
    }

    @Test
    void prepareWithoutAWorkerProvisionsNothing() {
        assertThrows(IllegalStateException.class, () -> workerDatabases(null).prepare());

        assertEquals(List.of(), calls);
    }

    @Test
    void dropRemovesOnlyTheWorkersDatabasesAndNeverTheTemplatesOrLogicalOnes() {
        workerDatabases(3).drop();

        assertEquals(List.of("drop orders_w3", "drop billing_w3"), calls);
    }

    @Test
    void dropWithoutAWorkerDropsNothing() {
        assertThrows(IllegalStateException.class, () -> workerDatabases(null).drop());

        assertEquals(List.of(), calls);
    }

    @Test
    void closeReleasesThePort() {
        workerDatabases(3).close();

        assertEquals(List.of("close"), calls);
    }

    @Test
    void logicalDatabaseNeedsAtLeastOneSource() {
        assertThrows(IllegalArgumentException.class, () -> new LogicalDatabase("orders", List.of()));
    }

    private WorkerDatabases workerDatabases(Integer worker) {
        return new WorkerDatabases(port, new DatabaseNames(List.of("orders", "billing"), worker), DATABASES);
    }
}
