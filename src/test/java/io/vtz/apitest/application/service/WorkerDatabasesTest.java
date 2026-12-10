package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.WorkerDatabasePort;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkerDatabasesTest {
    private static final List<LogicalDatabase> DATABASES = List.of(
            new LogicalDatabase("orders", List.of(Path.of("orders.sql"))),
            new LogicalDatabase("billing", List.of(Path.of("billing.sql"))));

    private final List<String> calls = new ArrayList<>();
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
    void prepareProvisionsEachLogicalDatabaseFromItsTemplateInConfigOrderThenWaitsForTheReplicaOnce() {
        workerDatabases(3).prepare();

        assertEquals(List.of(
                "provision orders orders_tpl orders_w3",
                "provision billing billing_tpl billing_w3",
                "await replica"), calls);
    }

    @Test
    void prepareWithNothingToProvisionWaitsForNothing() {
        new WorkerDatabases(port, new DatabaseNames(List.of(), 3), List.of()).prepare();

        assertEquals(List.of(), calls);
    }

    @Test
    void aReplicaFailureReachesTheCaller() {
        replicaFailure = new IllegalStateException("Replication is not running on jdbc:mysql://replica:3306/");

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> workerDatabases(3).prepare());

        assertEquals("Replication is not running on jdbc:mysql://replica:3306/", failure.getMessage());
        assertEquals(List.of(
                "provision orders orders_tpl orders_w3",
                "provision billing billing_tpl billing_w3",
                "await replica"), calls);
    }

    @Test
    void aProvisioningFailureSkipsTheWait() {
        WorkerDatabasePort failing = new WorkerDatabasePort() {
            @Override
            public void provision(LogicalDatabase database, DatabaseNames names) {
                throw new IllegalStateException("Failed to create " + names.physical(database.name()));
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

        assertThrows(IllegalStateException.class, () -> new WorkerDatabases(
                failing, new DatabaseNames(List.of("orders", "billing"), 3), DATABASES).prepare());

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
