package io.vtz.apitest.infrastructure.config;

import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.db.LogicalDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerDatabaseConfigTest {
    private static final String ORDERS_AND_BILLING = """
            mysql:
              jdbcUrl: jdbc:mysql://${DB_HOST}:3306/
              username: ${DB_USER}
              password: ${DB_PASSWORD}
            databases:
              orders:
                initSql: [db/orders/schema.sql, db/orders/seed]
              billing:
                initSql: [db/billing]
            """;

    @TempDir
    Path directory;

    @Test
    void configWithoutWorkerSectionsHasNothingToCreateAndKeepsReplicasOnThePrimaryByDefault() throws IOException {
        FrameworkConfig config = load("karate:\n  threads: 2\n");

        assertEquals(List.of(), config.toLogicalDatabases());
        assertEquals(List.of(), config.toDatabaseNames(3).logical());
        assertNull(config.toMysqlTarget());
        assertTrue(config.toReplicaToPrimary());
    }

    @Test
    void emptyMysqlAndDatabasesKeysAreTheSameAsNoKeys() throws IOException {
        FrameworkConfig config = load("mysql:\ndatabases:\n");

        assertEquals(List.of(), config.toLogicalDatabases());
        assertNull(config.toMysqlTarget());
        assertTrue(config.toReplicaToPrimary());
    }

    @Test
    void mysqlConnectionAndDatabasesComeFromTheFileWithVariablesSubstituted() throws IOException {
        FrameworkConfig config = load(ORDERS_AND_BILLING);

        assertEquals(new DatabaseTarget("jdbc:mysql://db.example:3306/", "setup", "secret"), config.toMysqlTarget());
        assertEquals(List.of(
                new LogicalDatabase("orders", List.of(Path.of("db/orders/schema.sql"), Path.of("db/orders/seed"))),
                new LogicalDatabase("billing", List.of(Path.of("db/billing")))), config.toLogicalDatabases());
        assertEquals(new DatabaseNames(List.of("orders", "billing"), 2), config.toDatabaseNames(2));
    }

    @Test
    void replicaConnectionUsesTheMysqlCredentialsAndIsAbsentWhenNotSet() throws IOException {
        assertNull(load(ORDERS_AND_BILLING).toMysqlReplicaTarget());
        assertNull(load("karate:\n  threads: 2\n").toMysqlReplicaTarget());
        assertNull(load("mysql:\n  jdbcUrl: jdbc:mysql://db.example:3306/\n  replicaJdbcUrl: \"  \"\n").toMysqlReplicaTarget());

        FrameworkConfig config = load(ORDERS_AND_BILLING.replace("password: ${DB_PASSWORD}",
                "password: ${DB_PASSWORD}\n  replicaJdbcUrl: jdbc:mysql://${DB_HOST}-replica:3306/"));

        assertEquals(new DatabaseTarget("jdbc:mysql://db.example-replica:3306/", "setup", "secret"),
                config.toMysqlReplicaTarget());
        assertEquals(new DatabaseTarget("jdbc:mysql://db.example:3306/", "setup", "secret"), config.toMysqlTarget());
    }

    @Test
    void replicaToPrimaryCanBeTurnedOff() throws IOException {
        assertEquals(false, load("mysql:\n  replicaToPrimary: false\n").toReplicaToPrimary());
        assertEquals(true, load("mysql:\n  replicaToPrimary: true\n").toReplicaToPrimary());
    }

    @Test
    void databaseWithoutSourcesIsRejectedByName() throws IOException {
        for (String yaml : new String[]{"databases:\n  orders:\n", "databases:\n  orders: {}\n", "databases:\n  orders:\n    initSql: []\n"}) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> load(yaml).toLogicalDatabases());
            assertTrue(failure.getMessage().contains("orders"), failure.getMessage());
        }
    }

    @Test
    void blankSourceEntryIsRejected() throws IOException {
        FrameworkConfig config = load("databases:\n  orders:\n    initSql: ['  ']\n");

        assertThrows(IllegalArgumentException.class, config::toLogicalDatabases);
    }

    @Test
    void invalidAndReservedLogicalNamesAreRejected() throws IOException {
        for (String name : new String[]{"or-ders", "orders_w1", "orders_tpl", "ato_meta"}) {
            FrameworkConfig config = load("databases:\n  " + name + ":\n    initSql: [a.sql]\n");
            assertThrows(IllegalArgumentException.class, () -> config.toDatabaseNames(1), name);
        }
    }

    @Test
    void unknownKeyUnderDatabasesIsRejectedAtLoad() {
        assertThrows(IllegalStateException.class, () -> load("databases:\n  orders:\n    initSqls: [a.sql]\n"));
    }

    @Test
    void databaseTargetsUseTheWorkerDatabaseOnlyForConfiguredLogicalNames() throws IOException {
        FrameworkConfig config = load("""
                databases:
                  orders:
                    initSql: [a.sql]
                database:
                  jdbcUrl: jdbc:mysql://db:3306/orders?useSSL=false
                  username: app
                  password: secret
                  targets:
                    billing:
                      jdbcUrl: jdbc:mysql://db:3306/billing
                    orders_archive:
                      jdbcUrl: jdbc:mysql://db:3306/orders_archive
                """);

        Map<String, DatabaseTarget> worker = config.toDatabaseTargets(config.toDatabaseNames(5));
        Map<String, DatabaseTarget> single = config.toDatabaseTargets();

        assertEquals("jdbc:mysql://db:3306/orders_w5?useSSL=false", worker.get("default").jdbcUrl());
        assertEquals("jdbc:mysql://db:3306/billing", worker.get("billing").jdbcUrl());
        assertEquals("jdbc:mysql://db:3306/orders_archive", worker.get("orders_archive").jdbcUrl());
        assertEquals("app", worker.get("default").username());
        assertEquals("jdbc:mysql://db:3306/orders?useSSL=false", single.get("default").jdbcUrl());
    }

    @Test
    void workerWithoutDatabasesSectionLeavesEveryTargetAlone() throws IOException {
        FrameworkConfig config = load("database:\n  jdbcUrl: jdbc:mysql://db:3306/orders\n");

        assertEquals("jdbc:mysql://db:3306/orders", config.toDatabaseTargets(config.toDatabaseNames(5)).get("default").jdbcUrl());
    }

    @Test
    void replicaEnvIsReadForEachApp() throws IOException {
        FrameworkConfig config = load("""
                apps:
                  orders:
                    command: [/opt/orders/server]
                    baseUrl: http://localhost:8081
                    dbEnv: { ORDERS_DB_NAME: orders }
                    replicaEnv: { ORDERS_REPLICA_DB_NAME: ORDERS_DB_NAME, ORDERS_REPLICA_HOST: ORDERS_DB_HOST }
                """);

        AppSpec app = config.toAppSpecs().getFirst();

        assertEquals(Map.of("ORDERS_REPLICA_DB_NAME", "ORDERS_DB_NAME", "ORDERS_REPLICA_HOST", "ORDERS_DB_HOST"), app.replicaEnv());
    }

    @Test
    void sharedDatabaseEnvMergesAppsAndKeepsOnlyKeysThatChange() throws IOException {
        FrameworkConfig config = load("""
                databases:
                  orders:
                    initSql: [a.sql]
                  billing:
                    initSql: [b.sql]
                apps:
                  one:
                    command: [/opt/one]
                    baseUrl: http://localhost:8081
                    dbEnv: { ORDERS_DB: orders, BILLING_DB: billing, PLAIN_DB: shared }
                  two:
                    command: [/opt/two]
                    baseUrl: http://localhost:8082
                    dbEnv: { ORDERS_DB: orders }
                """);

        assertEquals(Map.of("ORDERS_DB", "orders_w2", "BILLING_DB", "billing_w2"), config.toChildDatabaseEnv(config.toDatabaseNames(2), key -> null));
        assertEquals(Map.of(), config.toChildDatabaseEnv(config.toDatabaseNames(null), key -> null));
    }

    @Test
    void sharedDatabaseEnvRejectsOneKeyMappedToTwoDatabases() throws IOException {
        FrameworkConfig config = load("""
                databases:
                  orders:
                    initSql: [a.sql]
                  billing:
                    initSql: [b.sql]
                apps:
                  one:
                    command: [/opt/one]
                    baseUrl: http://localhost:8081
                    dbEnv: { MAIN_DB: orders }
                  two:
                    command: [/opt/two]
                    baseUrl: http://localhost:8082
                    dbEnv: { MAIN_DB: billing }
                """);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> config.toChildDatabaseEnv(config.toDatabaseNames(2), key -> null));

        assertTrue(failure.getMessage().contains("MAIN_DB"), failure.getMessage());
    }

    @Test
    void oneKeyMappedToTwoDatabasesIsAcceptedWhileNoneOfThemIsRenamed() throws IOException {
        FrameworkConfig config = load(TWO_APPS_SHARING_MAIN_DB.formatted("inventory", "ledger"));

        assertEquals(Map.of(), config.toChildDatabaseEnv(config.toDatabaseNames(null), key -> null));
        assertEquals(Map.of(), config.toChildDatabaseEnv(config.toDatabaseNames(2), key -> null));
    }

    @Test
    void oneKeyMappedToARenamedAndAnUnrenamedDatabaseIsRejected() throws IOException {
        FrameworkConfig config = load(TWO_APPS_SHARING_MAIN_DB.formatted("orders", "ledger"));

        assertEquals(Map.of(), config.toChildDatabaseEnv(config.toDatabaseNames(null), key -> null));
        assertThrows(IllegalArgumentException.class, () -> config.toChildDatabaseEnv(config.toDatabaseNames(2), key -> null));
    }

    @Test
    void childEnvironmentCopiesReplicaKeysFromTheEffectiveValueOfTheirPrimaryKey() throws IOException {
        FrameworkConfig config = load(REPLICA_APP);

        Map<String, String> environment = config.toChildDatabaseEnv(config.toDatabaseNames(2),
                key -> key.equals("ORDERS_HOST") ? "primary:3306" : null);

        assertEquals(Map.of("ORDERS_DB", "orders_w2", "ORDERS_REPLICA_DB", "orders_w2", "ORDERS_REPLICA_HOST", "primary:3306"),
                environment);
    }

    @Test
    void childEnvironmentSkipsAReplicaKeyWhoseSourceIsNotSetAndCopiesNothingWhenReplicaToPrimaryIsOff() throws IOException {
        FrameworkConfig config = load(REPLICA_APP);

        assertEquals(Map.of("ORDERS_DB", "orders_w2", "ORDERS_REPLICA_DB", "orders_w2"),
                config.toChildDatabaseEnv(config.toDatabaseNames(2), key -> null));
        config.mysql.replicaToPrimary = false;
        assertEquals(Map.of("ORDERS_DB", "orders_w2", "ORDERS_REPLICA_DB", "orders_w2"),
                config.toChildDatabaseEnv(config.toDatabaseNames(2), key -> "primary:3306"));
    }

    @Test
    void childEnvironmentCopiesReplicaKeysEvenWithoutAWorker() throws IOException {
        FrameworkConfig config = load(REPLICA_APP);

        assertEquals(Map.of("ORDERS_REPLICA_HOST", "primary:3306"),
                config.toChildDatabaseEnv(config.toDatabaseNames(null), key -> "primary:3306"));
    }

    @Test
    void legacyApiCarriesDbEnvAndReplicaEnv() throws IOException {
        FrameworkConfig config = load("""
                api:
                  command: [/opt/api]
                  dbEnv: { ORDERS_DB: orders }
                  replicaEnv: { REPLICA_HOST: PRIMARY_HOST }
                """);

        AppSpec api = config.toAppSpecs().getFirst();

        assertEquals(Map.of("ORDERS_DB", "orders"), api.dbEnv());
        assertEquals(Map.of("REPLICA_HOST", "PRIMARY_HOST"), api.replicaEnv());
    }

    private static final String TWO_APPS_SHARING_MAIN_DB = """
            databases:
              orders:
                initSql: [a.sql]
            apps:
              one:
                command: [/opt/one]
                baseUrl: http://localhost:8081
                dbEnv: { MAIN_DB: %s }
              two:
                command: [/opt/two]
                baseUrl: http://localhost:8082
                dbEnv: { MAIN_DB: %s }
            """;

    private static final String REPLICA_APP = """
            databases:
              orders:
                initSql: [a.sql]
            apps:
              one:
                command: [/opt/one]
                baseUrl: http://localhost:8081
                dbEnv: { ORDERS_DB: orders, ORDERS_REPLICA_DB: orders }
                replicaEnv: { ORDERS_REPLICA_HOST: ORDERS_HOST }
            """;

    private FrameworkConfig load(String yaml) throws IOException {
        Path file = Files.writeString(directory.resolve("ato.yml"), yaml);
        return new FrameworkConfigLoader(Map.of("DB_HOST", "db.example", "DB_USER", "setup", "DB_PASSWORD", "secret")).load(file);
    }
}
