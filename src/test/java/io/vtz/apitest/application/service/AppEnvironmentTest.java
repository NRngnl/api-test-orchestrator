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
        AppEnvironment environment = new AppEnvironment(new DotenvParser(), INHERITED, logical -> logical + "_w3", true);
        AppSpec app = app(null, Map.of("PLAIN", "orders"), Map.of("DB_KEY", "orders"));

        Map<String, String> resolved = environment.resolve(app);

        assertEquals("orders_w3", resolved.get("DB_KEY"));
        assertEquals("orders", resolved.get("PLAIN"));
    }

    @Test
    void replicaKeysCopyThePrimaryValuesIncludingThePhysicalDatabaseName() throws IOException {
        AppEnvironment environment = new AppEnvironment(new DotenvParser(), INHERITED, logical -> logical + "_w3", true);
        AppSpec app = appWithReplicas(
                envFile("DB_HOST=primary:3306\nDB_USER=writer\nREPLICA_HOST=replica:3306\nREPLICA_USER=reader\n"),
                Map.of("DB_NAME", "orders"),
                Map.of("REPLICA_HOST", "DB_HOST", "REPLICA_USER", "DB_USER", "REPLICA_NAME", "DB_NAME"));

        Map<String, String> resolved = environment.resolve(app);

        assertEquals("primary:3306", resolved.get("REPLICA_HOST"));
        assertEquals("writer", resolved.get("REPLICA_USER"));
        assertEquals("orders_w3", resolved.get("REPLICA_NAME"));
        assertEquals("orders_w3", resolved.get("DB_NAME"));
    }

    @Test
    void replicaKeysKeepTheirOwnValuesWhenReplicaToPrimaryIsOff() throws IOException {
        AppEnvironment environment = new AppEnvironment(new DotenvParser(), INHERITED, logical -> logical + "_w3", false);
        AppSpec app = appWithReplicas(
                envFile("DB_HOST=primary:3306\nREPLICA_HOST=replica:3306\n"),
                Map.of("DB_NAME", "orders", "REPLICA_NAME", "orders"),
                Map.of("REPLICA_HOST", "DB_HOST"));

        Map<String, String> resolved = environment.resolve(app);

        assertEquals("replica:3306", resolved.get("REPLICA_HOST"));
        assertEquals("orders_w3", resolved.get("REPLICA_NAME"));
    }

    @Test
    void replicaKeyWhoseSourceIsNotSetFailsNamingBothKeys() {
        AppSpec app = appWithReplicas(null, Map.of(), Map.of("REPLICA_HOST", "DB_HOST"));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> identityEnvironment().resolve(app));

        assertEquals("App orders: replicaEnv REPLICA_HOST copies DB_HOST, which is not set", error.getMessage());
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
        return new AppEnvironment(new DotenvParser(), INHERITED, UnaryOperator.identity(), true);
    }

    private static AppSpec appWithReplicas(Path envFile, Map<String, String> dbEnv, Map<String, String> replicaEnv) {
        URI url = URI.create("http://127.0.0.1:1/");
        return new AppSpec("orders", List.of("orders"), null, envFile, Map.of(), dbEnv, replicaEnv, url,
                new HealthCheck(HealthCheck.Kind.HTTP, url, Duration.ofSeconds(1), Duration.ofMillis(10)),
                null, List.of());
    }

    private static AppSpec app(Path envFile, Map<String, String> environment, Map<String, String> dbEnv) {
        URI url = URI.create("http://127.0.0.1:1/");
        return new AppSpec("orders", List.of("orders"), null, envFile, environment, dbEnv, Map.of(), url,
                new HealthCheck(HealthCheck.Kind.HTTP, url, Duration.ofSeconds(1), Duration.ofMillis(10)),
                null, List.of());
    }
}
