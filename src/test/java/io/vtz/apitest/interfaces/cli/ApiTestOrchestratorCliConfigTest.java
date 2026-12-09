package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import io.vtz.apitest.interfaces.facade.ApiTestOrchestrator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiTestOrchestratorCliConfigTest {
    private static final String CONFIG_PROPERTY = "ato.config";

    @TempDir
    Path directory;

    private String savedConfigProperty;
    private PrintStream savedErr;
    private ByteArrayOutputStream err;

    @BeforeEach
    void captureProcessState() {
        savedConfigProperty = System.getProperty(CONFIG_PROPERTY);
        System.clearProperty(CONFIG_PROPERTY);
        savedErr = System.err;
        err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreProcessState() {
        System.setErr(savedErr);
        if (savedConfigProperty == null) {
            System.clearProperty(CONFIG_PROPERTY);
        } else {
            System.setProperty(CONFIG_PROPERTY, savedConfigProperty);
        }
    }

    @Test
    void configFlagIsVisibleToFeaturesThroughTheFacade() throws IOException {
        Path file = writeConfig("flag.yml", 3, true);

        FrameworkConfig loaded = cliFor(file).loadConfig();

        try (ApiTestOrchestrator facade = ApiTestOrchestrator.fromEnvironment()) {
            assertEquals(3, facade.config().karate.threads);
            assertTrue(facade.config().karate.mockKeepAlive);
        }
        assertEquals(file.toString(), System.getProperty(CONFIG_PROPERTY));
        assertEquals(file.toString(), loaded.karate.systemProperties.get(CONFIG_PROPERTY));
    }

    @Test
    void explicitConfigWinsOverPresetPropertyAndWarnsOnceNamingBothPaths() throws IOException {
        Path preset = writeConfig("preset.yml", 9, false);
        Path explicit = writeConfig("explicit.yml", 3, true);
        System.setProperty(CONFIG_PROPERTY, preset.toString());

        cliFor(explicit).loadConfig();

        try (ApiTestOrchestrator facade = ApiTestOrchestrator.fromEnvironment()) {
            assertEquals(3, facade.config().karate.threads);
        }
        String warnings = err.toString(StandardCharsets.UTF_8);
        assertEquals(1, warnings.lines().count());
        assertTrue(warnings.contains(explicit.toString()));
        assertTrue(warnings.contains(preset.toString()));
    }

    @Test
    void samePresetPathDoesNotWarn() throws IOException {
        Path file = writeConfig("same.yml", 3, false);
        System.setProperty(CONFIG_PROPERTY, directory.resolve("./same.yml").toString());

        cliFor(file).loadConfig();

        assertEquals("", err.toString(StandardCharsets.UTF_8));
        assertEquals(file.toString(), System.getProperty(CONFIG_PROPERTY));
    }

    @Test
    void relativeConfigPathIsPublishedAsAbsolute() throws IOException {
        Path file = writeConfig("relative.yml", 3, false);
        Path relative = Path.of("").toAbsolutePath().relativize(file);

        cliFor(relative).loadConfig();

        assertEquals(file.toString(), System.getProperty(CONFIG_PROPERTY));
    }

    @Test
    void runWithoutConfigFlagLeavesPresetPropertyUntouched() {
        System.setProperty(CONFIG_PROPERTY, "/preset/ato.yml");

        new ApiTestOrchestratorCli().loadConfig();

        assertEquals("/preset/ato.yml", System.getProperty(CONFIG_PROPERTY));
        assertEquals("", err.toString(StandardCharsets.UTF_8));
    }

    private ApiTestOrchestratorCli cliFor(Path config) {
        ApiTestOrchestratorCli cli = new ApiTestOrchestratorCli();
        cli.configPath = config;
        return cli;
    }

    private Path writeConfig(String name, int threads, boolean mockKeepAlive) throws IOException {
        return Files.writeString(directory.resolve(name), """
                karate:
                  threads: %d
                  mockKeepAlive: %b
                """.formatted(threads, mockKeepAlive));
    }
}
