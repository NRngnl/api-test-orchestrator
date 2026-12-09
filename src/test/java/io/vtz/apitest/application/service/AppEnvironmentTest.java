package io.vtz.apitest.application.service;

import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.app.HealthCheck;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AppEnvironmentTest {
    private static final Map<String, String> INHERITED = Map.of("SHARED", "inherited", "INHERITED_ONLY", "inherited");

    @TempDir
    Path directory;

    @Test
    void envFileBeatsInheritedEnvironment() throws IOException {
        AppSpec app = app(envFile("SHARED=file\nFILE_ONLY=file\n"), Map.of(), Map.of());

        Map<String, String> resolved = identityEnvironment().resolve(app);

        assertEquals("file", resolved.get("SHARED"));
        assertEquals("file", resolved.get("FILE_ONLY"));
        assertEquals("inherited", resolved.get("INHERITED_ONLY"));
    }

    @Test
    void environmentBeatsEnvFile() throws IOException {
        AppSpec app = app(envFile("SHARED=file\nKEPT=file\n"), Map.of("SHARED", "environment"), Map.of());

        Map<String, String> resolved = identityEnvironment().resolve(app);

        assertEquals("environment", resolved.get("SHARED"));
        assertEquals("file", resolved.get("KEPT"));
    }

    @Test
    void dbEnvBeatsEverythingElse() throws IOException {
        AppSpec app = app(
                envFile("SHARED=file\nDB_KEY=file\n"),
                Map.of("SHARED", "environment", "DB_KEY", "environment"),
                Map.of("DB_KEY", "orders", "SHARED", "billing"));

        Map<String, String> resolved = identityEnvironment().resolve(app);

        assertEquals("orders", resolved.get("DB_KEY"));
        assertEquals("billing", resolved.get("SHARED"));
    }

    @Test
    void dbEnvValuesGoThroughTheDatabaseNameMapping() {
        AppEnvironment environment = new AppEnvironment(new DotenvParser(), INHERITED, logical -> logical + "_w3");
        AppSpec app = app(null, Map.of("PLAIN", "orders"), Map.of("DB_KEY", "orders"));

        Map<String, String> resolved = environment.resolve(app);

        assertEquals("orders_w3", resolved.get("DB_KEY"));
        assertEquals("orders", resolved.get("PLAIN"));
    }

    @Test
    void appWithoutEnvFileGetsInheritedPlusEnvironment() {
        AppSpec app = app(null, Map.of("EXTRA", "value"), Map.of());

        Map<String, String> resolved = identityEnvironment().resolve(app);

        assertEquals(Map.of("SHARED", "inherited", "INHERITED_ONLY", "inherited", "EXTRA", "value"), resolved);
    }

    @Test
    void missingEnvFileFailsNamingTheFile() {
        Path missing = directory.resolve("absent.env");
        AppSpec app = app(missing, Map.of(), Map.of());

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> identityEnvironment().resolve(app));

        assertEquals("Failed to read env file: " + missing, error.getMessage());
    }

    private Path envFile(String content) throws IOException {
        return Files.writeString(directory.resolve("app.env"), content);
    }

    private static AppEnvironment identityEnvironment() {
        return new AppEnvironment(new DotenvParser(), INHERITED, UnaryOperator.identity());
    }

    private static AppSpec app(Path envFile, Map<String, String> environment, Map<String, String> dbEnv) {
        URI url = URI.create("http://127.0.0.1:1/");
        return new AppSpec("orders", List.of("orders"), null, envFile, environment, dbEnv, url,
                new HealthCheck(HealthCheck.Kind.HTTP, url, Duration.ofSeconds(1), Duration.ofMillis(10)),
                null, List.of());
    }
}
