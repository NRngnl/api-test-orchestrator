package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import io.vtz.apitest.infrastructure.config.WorkerDatabaseSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ApiTestOrchestratorWorkerTest {
    private String savedWorker;

    @BeforeEach
    void saveWorkerProperty() {
        savedWorker = System.getProperty(ApiTestOrchestrator.WORKER_PROPERTY);
        System.clearProperty(ApiTestOrchestrator.WORKER_PROPERTY);
    }

    @AfterEach
    void restoreWorkerProperty() {
        if (savedWorker == null) {
            System.clearProperty(ApiTestOrchestrator.WORKER_PROPERTY);
        } else {
            System.setProperty(ApiTestOrchestrator.WORKER_PROPERTY, savedWorker);
        }
    }

    @Test
    void dbNameMapsConfiguredLogicalNamesForTheGivenWorker() {
        try (ApiTestOrchestrator first = new ApiTestOrchestrator(config("orders", "billing"), 1);
             ApiTestOrchestrator second = new ApiTestOrchestrator(config("orders", "billing"), 2)) {
            assertEquals("orders_w1", first.dbName("orders"));
            assertEquals("billing_w1", first.dbName("billing"));
            assertEquals("orders_w2", second.dbName("orders"));
            assertEquals("shared", first.dbName("shared"));
        }
    }

    @Test
    void dbNameIsTheLogicalNameWithoutAWorker() {
        try (ApiTestOrchestrator orchestrator = new ApiTestOrchestrator(config("orders"), null)) {
            assertEquals("orders", orchestrator.dbName("orders"));
        }
    }

    @Test
    void dbNameIsTheLogicalNameForAWorkerWhenNoDatabasesAreConfigured() {
        try (ApiTestOrchestrator orchestrator = new ApiTestOrchestrator(new FrameworkConfig(), 4)) {
            assertEquals("orders", orchestrator.dbName("orders"));
        }
    }

    @Test
    void dbNameIsStatelessAcrossRebuildsFromTheSameConfig() {
        FrameworkConfig config = config("orders");
        System.setProperty(ApiTestOrchestrator.WORKER_PROPERTY, "6");

        try (ApiTestOrchestrator first = new ApiTestOrchestrator(config);
             ApiTestOrchestrator second = new ApiTestOrchestrator(config)) {
            assertEquals("orders_w6", first.dbName("orders"));
            assertEquals("orders_w6", second.dbName("orders"));
        }
    }

    @Test
    void workerPropertyIsReadWhenSetAndRejectedWhenNotANumber() {
        assertNull(ApiTestOrchestrator.workerFromProperty());
        System.setProperty(ApiTestOrchestrator.WORKER_PROPERTY, " 7 ");
        assertEquals(7, ApiTestOrchestrator.workerFromProperty());
        System.setProperty(ApiTestOrchestrator.WORKER_PROPERTY, "seven");
        assertThrows(IllegalArgumentException.class, ApiTestOrchestrator::workerFromProperty);
    }

    @Test
    void execCmdChildrenGetTheWorkerDatabaseNameUnlessTheCallPassesItsOwn() {
        FrameworkConfig config = configWithApp("orders");
        List<String> echo = List.of("/bin/sh", "-c", "echo db=$ORDERS_DB");

        try (ApiTestOrchestrator orchestrator = new ApiTestOrchestrator(config, 3)) {
            assertEquals("db=orders_w3", orchestrator.process().execCmd(Map.of("args", echo)).output().trim());
            assertEquals("db=explicit",
                    orchestrator.process().execCmd(Map.of("args", echo, "env", Map.of("ORDERS_DB", "explicit"))).output().trim());
        }
    }

    @Test
    void execCmdChildrenKeepTheirEnvironmentWithoutAWorker() {
        try (ApiTestOrchestrator orchestrator = new ApiTestOrchestrator(configWithApp("orders"), null)) {
            String output = orchestrator.process().execCmd(Map.of(
                    "args", List.of("/bin/sh", "-c", "echo db=$ORDERS_DB"), "env", Map.of("ORDERS_DB", "from-call"))).output();

            assertEquals("db=from-call", output.trim());
        }
    }

    @Test
    void execCmdChildrenGetReplicaKeysCopiedFromTheirPrimaryKeyUnlessTheCallPassesItsOwn() {
        FrameworkConfig config = configWithApp("orders");
        config.apps.get("orders").replicaEnv = Map.of("ORDERS_REPLICA_HOST", "ORDERS_HOST");
        List<String> echo = List.of("/bin/sh", "-c", "echo host=$ORDERS_REPLICA_HOST");
        Map<String, Object> primary = Map.of("ORDERS_HOST", "primary:3306", "ORDERS_REPLICA_HOST", "replica:3306");

        try (ApiTestOrchestrator orchestrator = new ApiTestOrchestrator(config, 3)) {
            assertEquals("host=primary:3306",
                    orchestrator.process().execCmd(Map.of("args", echo, "env", Map.of("ORDERS_HOST", "primary:3306"))).output().trim());
            assertEquals("host=replica:3306",
                    orchestrator.process().execCmd(Map.of("args", echo, "env", primary)).output().trim());
        }
    }

    @Test
    void execCmdChildrenKeepTheirReplicaKeysWhenReplicaToPrimaryIsOff() {
        FrameworkConfig config = configWithApp("orders");
        config.apps.get("orders").replicaEnv = Map.of("ORDERS_REPLICA_HOST", "ORDERS_HOST");
        config.mysql.replicaToPrimary = false;

        try (ApiTestOrchestrator orchestrator = new ApiTestOrchestrator(config, 3)) {
            String output = orchestrator.process().execCmd(Map.of(
                    "args", List.of("/bin/sh", "-c", "echo host=$ORDERS_REPLICA_HOST"),
                    "env", Map.of("ORDERS_HOST", "primary:3306", "ORDERS_REPLICA_HOST", "replica:3306"))).output();

            assertEquals("host=replica:3306", output.trim());
        }
    }

    private static FrameworkConfig configWithApp(String logicalName) {
        FrameworkConfig config = config(logicalName);
        FrameworkConfig.App app = new FrameworkConfig.App();
        app.command = List.of("/opt/orders/server");
        app.baseUrl = "http://localhost:8081";
        app.dbEnv = Map.of("ORDERS_DB", logicalName);
        config.apps.put("orders", app);
        return config;
    }

    private static FrameworkConfig config(String... logicalNames) {
        FrameworkConfig config = new FrameworkConfig();
        for (String name : logicalNames) {
            config.databases.put(name, new WorkerDatabaseSettings.Source());
        }
        return config;
    }
}
