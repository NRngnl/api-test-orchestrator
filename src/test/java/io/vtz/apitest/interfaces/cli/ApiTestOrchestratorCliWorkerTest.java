package io.vtz.apitest.interfaces.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.db.LogicalDatabase;
import io.vtz.apitest.infrastructure.db.MysqlWorkerDatabases;
import io.vtz.apitest.testsupport.StubHttpApp;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiTestOrchestratorCliWorkerTest extends CliWorkerFixture {
    @Test
    void workerCreatesItsDatabasesBeforeKarateStartsAndTheFacadesSeeTheWorker() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES, 3);
        cli.karateRunner = request -> {
            calls.add("karate worker=" + System.getProperty(WORKER_PROPERTY));
            return PASSED;
        };

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(3, calls.size());
        assertEquals(Set.of(
                "provision orders orders_tpl orders_w3",
                "provision billing billing_tpl billing_w3"), Set.copyOf(calls.subList(0, 2)));
        assertEquals("karate worker=3", calls.get(2));
        assertEquals(new DatabaseTarget("jdbc:mysql://db.example:3306/", "setup", null), targets.getFirst());
        assertNull(replicas.getFirst());
        assertTrue(out().contains("[engine] worker 3 databases: orders_w3, billing_w3"), out());
    }

    @Test
    void theReplicaIsWaitedForAfterTheDatabasesExistAndBeforeAnyAppStarts() throws IOException {
        ApiTestOrchestratorCli cli = cli(WITH_REPLICA + appWithReplicaKeys(), 3);
        cli.workerDatabasePorts = (target, replica) -> {
            replicas.add(replica);
            return new RecordingPort() {
                @Override
                public void awaitReplica() {
                    calls.add("await replica, apps started: " + out().contains("[orders]"));
                }
            };
        };
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(4, calls.size());
        assertEquals(Set.of(
                "provision orders orders_tpl orders_w3",
                "provision billing billing_tpl billing_w3"), Set.copyOf(calls.subList(0, 2)));
        assertEquals(List.of("await replica, apps started: false", "karate"), calls.subList(2, 4));
        assertEquals(new DatabaseTarget("jdbc:mysql://replica.example:3306/", "setup", null), replicas.getFirst());
        assertTrue(out().contains("[orders] db=orders_w3"), out());
    }

    @Test
    void aReplicaThatDoesNotCatchUpStopsTheRunBeforeAnyAppStarts() throws IOException {
        ApiTestOrchestratorCli cli = cli(WITH_REPLICA + appWithReplicaKeys(), 3);
        cli.workerDatabasePorts = (target, replica) -> new RecordingPort() {
            @Override
            public void awaitReplica() {
                throw new IllegalStateException(
                        "Timed out after 60 s waiting for the replica jdbc:mysql://replica.example:3306/");
            }
        };
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(1, exitCode);
        assertEquals(Set.of("provision orders orders_tpl orders_w3", "provision billing billing_tpl billing_w3"), Set.copyOf(calls));
        assertTrue(err().contains("[engine:error] Timed out after 60 s waiting for the replica jdbc:mysql://replica.example:3306/"), err());
        assertFalse(out().contains("[orders]"), out());
    }

    @Test
    void droppingWorkerDatabasesDoesNotWaitForTheReplica() throws IOException {
        ApiTestOrchestratorCli cli = cli(WITH_REPLICA, 3);
        cli.dropWorkerDatabases = true;
        cli.workerDatabasePorts = (target, replica) -> new RecordingPort() {
            @Override
            public void awaitReplica() {
                calls.add("await replica");
            }
        };

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(List.of("drop orders_w3", "drop billing_w3"), calls);
    }

    @Test
    void appsGetThePhysicalDatabaseNameAndTheirReplicaKeysPointAtThePrimaryByDefault() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES + appWithReplicaKeys(), 3);
        cli.karateRunner = request -> PASSED;

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertTrue(out().contains("[orders] db=orders_w3 replica_db=orders_w3 replica_host=primary:3306"), out());
    }

    @Test
    void replicaKeysKeepTheirValuesWhenReplicaToPrimaryIsOff() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES.replace("username: setup", "username: setup\n  replicaToPrimary: false")
                + appWithReplicaKeys(), 3);
        cli.karateRunner = request -> PASSED;

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertTrue(out().contains("[orders] db=orders_w3 replica_db=orders_w3 replica_host=replica:3306"), out());
    }

    @Test
    void withoutWorkerNothingIsCreatedNamesStayLogicalAndAPresetWorkerPropertyIsCleared() throws IOException {
        System.setProperty(WORKER_PROPERTY, "9");
        ApiTestOrchestratorCli cli = cli(DATABASES + appWithReplicaKeys(), null);
        cli.karateRunner = request -> {
            calls.add("karate worker=" + System.getProperty(WORKER_PROPERTY));
            return PASSED;
        };

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(List.of("karate worker=null"), calls);
        assertTrue(out().contains("[orders] db=orders replica_db=orders replica_host=primary:3306"), out());
        assertNull(System.getProperty(WORKER_PROPERTY));
    }

    @Test
    void workerWithoutMysqlOrDatabasesSectionsChangesNothing() throws IOException {
        ApiTestOrchestratorCli cli = cli(appWithReplicaKeys(), 3);
        cli.workerDatabasePorts = MysqlWorkerDatabases::new;
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(List.of("karate"), calls);
        assertTrue(out().contains("[orders] db=orders replica_db=orders replica_host=primary:3306"), out());
        assertFalse(out().contains("databases:"), out());
    }

    @Test
    void databasesWithoutAMysqlConnectionFailTheRunBeforeKarateStarts() throws IOException {
        ApiTestOrchestratorCli cli = cli("databases:\n  orders:\n    initSql: [orders.sql]\n", 3);
        cli.workerDatabasePorts = MysqlWorkerDatabases::new;
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(1, exitCode);
        assertEquals(List.of(), calls);
        assertTrue(err().contains("[engine:error] mysql.jdbcUrl is required"), err());
    }

    @Test
    void failureToCreateDatabasesStopsTheRunBeforeAnyAppStarts() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES + appWithReplicaKeys(), 3);
        cli.workerDatabasePorts = (target, replica) -> new RecordingPort() {
            @Override
            public void provision(LogicalDatabase database, DatabaseNames names) {
                throw new IllegalStateException("Failed to create " + names.physical(database.name()) + ": connection refused");
            }
        };
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(1, exitCode);
        assertEquals(List.of(), calls);
        assertTrue(err().contains("[engine:error] Failed to create orders_w3: connection refused"), err());
        assertFalse(out().contains("[orders]"), out());
    }

    @Test
    void invalidDatabaseNameFailsTheRunWithAnEngineError() throws IOException {
        ApiTestOrchestratorCli cli = cli("databases:\n  orders_w1:\n    initSql: [a.sql]\n", 3);
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(1, exitCode);
        assertEquals(List.of(), calls);
        assertTrue(err().contains("[engine:error] Logical database name is reserved"), err());
    }

    @Test
    void oneDbEnvKeyMappedToTwoDatabasesFailsBeforeAnythingIsCreated() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES + """
                apps:
                  one:
                    command: [/opt/one]
                    baseUrl: http://127.0.0.1:1
                    dbEnv: { MAIN_DB: orders }
                  two:
                    command: [/opt/two]
                    baseUrl: http://127.0.0.1:2
                    dbEnv: { MAIN_DB: billing }
                """, 3);
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(1, exitCode);
        assertEquals(List.of(), calls);
        assertTrue(err().contains("MAIN_DB"), err());
    }

    @Test
    void oneDbEnvKeyMappedToTwoDatabasesIsAcceptedWithoutAWorker() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES + TWO_APPS_SHARING_A_KEY, null);
        cli.noApi = true;
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(List.of("karate"), calls);
        assertEquals("", err());
    }

    @Test
    void oneDbEnvKeyMappedToTwoDatabasesIsAcceptedWhenNeitherIsConfigured() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES.replace("orders:", "inventory:").replace("billing:", "ledger:")
                + TWO_APPS_SHARING_A_KEY, 3);
        cli.noApi = true;
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(3, calls.size());
        assertEquals(Set.of("provision inventory inventory_tpl inventory_w3", "provision ledger ledger_tpl ledger_w3"),
                Set.copyOf(calls.subList(0, 2)));
        assertEquals("karate", calls.get(2));
    }

    @Test
    void anAppWithoutDbEnvIsWarnedAboutUnderAWorkerAndNotWithoutOne() throws IOException {
        ApiTestOrchestratorCli withWorker = cli(DATABASES + appWithoutDbEnv(), 3);
        withWorker.karateRunner = request -> PASSED;

        assertEquals(0, withWorker.call());
        assertTrue(err().contains("[engine:warn] app 'plain' has no dbEnv"), err());

        ApiTestOrchestratorCli withoutWorker = cli(DATABASES + appWithoutDbEnv(), null);
        withoutWorker.karateRunner = request -> PASSED;
        int errorLength = err().length();

        assertEquals(0, withoutWorker.call());
        assertEquals(errorLength, err().length());
    }

    @Test
    void theLegacyApiWithoutDbEnvIsWarnedAboutToo() throws IOException {
        int port = StubHttpApp.freePort();
        String legacy = """
                api:
                  command: %s
                  healthUrl: http://127.0.0.1:%d/
                  healthIntervalMillis: 50
                """.formatted(new ObjectMapper().writeValueAsString(
                StubHttpApp.serve(port, directory)), port);
        ApiTestOrchestratorCli cli = cli(DATABASES + legacy, 3);
        cli.karateRunner = request -> PASSED;

        assertEquals(0, cli.call());
        assertTrue(err().contains("[engine:warn] app 'api' has no dbEnv"), err());
    }

    @Test
    void theDatabasePortIsClosedAfterARunAndAfterAFailedStart() throws IOException {
        ApiTestOrchestratorCli passing = cli(DATABASES, 3);
        passing.karateRunner = request -> PASSED;
        passing.call();
        assertTrue(closed);

        closed = false;
        ApiTestOrchestratorCli failing = cli(DATABASES, 3);
        failing.workerDatabasePorts = (target, replica) -> new RecordingPort() {
            @Override
            public void provision(LogicalDatabase database, DatabaseNames names) {
                throw new IllegalStateException("in use");
            }
        };
        failing.karateRunner = karateRecorder();

        assertEquals(1, failing.call());
        assertTrue(closed);
    }

    private static final String WITH_REPLICA =
            DATABASES.replace("username: setup", "username: setup\n  replicaJdbcUrl: jdbc:mysql://replica.example:3306/");

    private static final String TWO_APPS_SHARING_A_KEY = """
            apps:
              one:
                command: [/opt/one]
                baseUrl: http://127.0.0.1:1
                dbEnv: { MAIN_DB: one_database }
              two:
                command: [/opt/two]
                baseUrl: http://127.0.0.1:2
                dbEnv: { MAIN_DB: two_database }
            """;
}
