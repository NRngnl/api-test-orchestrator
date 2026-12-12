package io.vtz.apitest.infrastructure.config;

import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameworkConfigLoaderTest {
    @TempDir
    Path tempDir;

    @Test
    void substitutesVariablesBeforeParsingConfig() throws Exception {
        Path configPath = Files.createTempFile("api-test-orchestrator", ".yml");
        Files.writeString(configPath, """
                database:
                  jdbcUrl: "${DB_URL}"
                  username: "${DB_USER}"
                  password: "${DB_PASSWORD}"
                  defaults:
                    tenant_id: ${TENANT_ID}
                """);

        FrameworkConfig config = new FrameworkConfigLoader(Map.of(
                "DB_URL", "jdbc:mysql://localhost:3306/test_db",
                "DB_USER", "root",
                "DB_PASSWORD", "secret",
                "TENANT_ID", "7")).load(configPath);

        assertEquals("jdbc:mysql://localhost:3306/test_db", config.database.jdbcUrl);
        assertEquals("root", config.database.username);
        assertEquals("secret", config.database.password);
        assertEquals(7, config.database.defaults.get("tenant_id"));
    }

    @Test
    void loadsJsonLogColorConfiguration() throws Exception {
        Path configPath = Files.createTempFile("api-test-orchestrator", ".yml");
        Files.writeString(configPath, """
                logging:
                  colors: true
                  jsonLogColors:
                    DEBUG: cyan
                    INFO: green
                    WARN: yellow
                    ERROR: magenta
                  jsonLogTypeColors:
                    apiError: red
                    apiSql: bright-blue
                    apiBodyDump: green
                    apiRequest: bright-white dimmed
                    apiGeneral: bright-white dimmed
                  jsonLogHighlightColors:
                    sql: bright-yellow
                    rowsAffected: bright-green
                    statusOk: green
                    statusError: bright-red
                """);

        FrameworkConfig config = new FrameworkConfigLoader(Map.of()).load(configPath);

        assertTrue(config.logging.colors);
        assertEquals("cyan", config.logging.jsonLogColors.get("DEBUG"));
        assertEquals("green", config.logging.jsonLogColors.get("INFO"));
        assertEquals("yellow", config.logging.jsonLogColors.get("WARN"));
        assertEquals("magenta", config.logging.jsonLogColors.get("ERROR"));
        assertEquals("red", config.logging.jsonLogTypeColors.get("apiError"));
        assertEquals("bright-blue", config.logging.jsonLogTypeColors.get("apiSql"));
        assertEquals("green", config.logging.jsonLogTypeColors.get("apiBodyDump"));
        assertEquals("bright-white dimmed", config.logging.jsonLogTypeColors.get("apiRequest"));
        assertEquals("bright-white dimmed", config.logging.jsonLogTypeColors.get("apiGeneral"));
        assertEquals("bright-yellow", config.logging.jsonLogHighlightColors.get("sql"));
        assertEquals("bright-green", config.logging.jsonLogHighlightColors.get("rowsAffected"));
        assertEquals("green", config.logging.jsonLogHighlightColors.get("statusOk"));
        assertEquals("bright-red", config.logging.jsonLogHighlightColors.get("statusError"));
    }

    @Test
    void mockStopModeDefaultsToFastAndLoadsWaitFromKarateSection() throws Exception {
        Path configPath = Files.createTempFile("api-test-orchestrator", ".yml");
        Files.writeString(configPath, """
                karate:
                  mockStopMode: wait
                """);

        assertEquals(StopMode.FAST, new FrameworkConfig().toMockStopMode());
        assertEquals(StopMode.WAIT, new FrameworkConfigLoader(Map.of()).load(configPath).toMockStopMode());
    }

    @Test
    void mockKeepAliveDefaultsToFalseAndLoadsTrueFromKarateSection() throws Exception {
        Path configPath = Files.createTempFile("api-test-orchestrator", ".yml");
        Files.writeString(configPath, """
                karate:
                  mockKeepAlive: true
                """);

        assertFalse(new FrameworkConfig().toMockKeepAlive());
        assertTrue(new FrameworkConfigLoader(Map.of()).load(configPath).toMockKeepAlive());
    }

    @Test
    void returnsIsolatedDefensiveCopiesAcrossRepeatedLoads() throws Exception {
        Path configPath = Files.writeString(tempDir.resolve("cached.yml"), """
                karate:
                  threads: 3
                  systemProperties:
                    mode: test
                database:
                  defaults:
                    tenant_id: 7
                  tableDefaults:
                    orders:
                      status: OPEN
                logging:
                  includePatterns: ["orders"]
                """);

        FrameworkConfig first = new FrameworkConfigLoader(Map.of()).load(configPath);
        first.karate.threads = 99;
        first.karate.systemProperties.put("mode", "mutated");
        first.database.defaults.put("tenant_id", 999);
        first.database.tableDefaults.get("orders").put("status", "CLOSED");
        first.logging.includePatterns.add("mutated");

        FrameworkConfig second = new FrameworkConfigLoader(Map.of()).load(configPath);

        assertNotSame(first, second);
        assertEquals(3, second.karate.threads);
        assertEquals("test", second.karate.systemProperties.get("mode"));
        assertEquals(7, second.database.defaults.get("tenant_id"));
        assertEquals("OPEN", second.database.tableDefaults.get("orders").get("status"));
        assertEquals(List.of("orders"), second.logging.includePatterns);
    }

    @Test
    void invalidatesCacheWhenFileContentOrVariablesChange() throws Exception {
        Path configPath = Files.writeString(tempDir.resolve("dynamic.yml"), """
                karate:
                  threads: 2
                database:
                  username: "${LOADER_TEST_USER}"
                """);

        FrameworkConfig first = new FrameworkConfigLoader(Map.of("LOADER_TEST_USER", "alice")).load(configPath);
        FrameworkConfig second = new FrameworkConfigLoader(Map.of("LOADER_TEST_USER", "bob")).load(configPath);
        assertEquals("alice", first.database.username);
        assertEquals("bob", second.database.username);

        String propKey = "ATO_LOADER_SYSPROP_TEST";
        Path sysPropConfig = Files.writeString(tempDir.resolve("sysprop.yml"), """
                database:
                  username: "${ATO_LOADER_SYSPROP_TEST}"
                """);
        try {
            System.setProperty(propKey, "first-prop");
            assertEquals("first-prop", new FrameworkConfigLoader().load(sysPropConfig).database.username);
            System.setProperty(propKey, "second-prop");
            assertEquals("second-prop", new FrameworkConfigLoader().load(sysPropConfig).database.username);
        } finally {
            System.clearProperty(propKey);
        }

        Files.writeString(configPath, """
                karate:
                  threads: 8
                database:
                  username: "${LOADER_TEST_USER}"
                """);
        Files.setLastModifiedTime(configPath, FileTime.from(Instant.now().plusSeconds(5)));

        FrameworkConfig reloaded = new FrameworkConfigLoader(Map.of("LOADER_TEST_USER", "alice")).load(configPath);
        assertEquals(8, reloaded.karate.threads);
        assertEquals("alice", reloaded.database.username);
    }

    @Test
    void loadsAndCachesJsonAndTomlConfigsWithDefensiveCopies() throws Exception {
        Path jsonPath = Files.writeString(tempDir.resolve("config.json"), """
                {
                  "karate": { "threads": 5, "tags": ["@smoke"] }
                }
                """);
        Path tomlPath = Files.writeString(tempDir.resolve("config.toml"), """
                [karate]
                threads = 6
                """);

        FrameworkConfig jsonFirst = new FrameworkConfigLoader(Map.of()).load(jsonPath);
        jsonFirst.karate.tags.add("@mutated");
        FrameworkConfig jsonSecond = new FrameworkConfigLoader(Map.of()).load(jsonPath);
        assertEquals(5, jsonSecond.karate.threads);
        assertEquals(List.of("@smoke"), jsonSecond.karate.tags);

        FrameworkConfig tomlFirst = new FrameworkConfigLoader(Map.of()).load(tomlPath);
        tomlFirst.karate.threads = 1;
        FrameworkConfig tomlSecond = new FrameworkConfigLoader(Map.of()).load(tomlPath);
        assertEquals(6, tomlSecond.karate.threads);
    }
}
