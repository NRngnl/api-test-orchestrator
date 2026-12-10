package io.vtz.apitest.infrastructure.config;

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
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppsConfigTest {
    @TempDir
    Path directory;

    @Test
    void configWithoutApiOrAppsHasNoApps() throws IOException {
        assertEquals(List.of(), load("karate:\n  threads: 2\n").toAppSpecs());
    }

    @Test
    void emptyAppsKeyIsTheSameAsNoApps() throws IOException {
        assertEquals(List.of(), load("apps:\n").toAppSpecs());
    }

    @Test
    void apiKeyWithEveryChildCommentedOutIsTheSameAsNoApi() throws IOException {
        assertEquals(List.of(), load("api:\n  # command: [/opt/example/server]\nkarate:\n  threads: 2\n").toAppSpecs());
    }

    @Test
    void legacyApiBecomesOneAppNamedApiWithTcpHealthAndItsOwnSettings() throws IOException {
        FrameworkConfig config = load("""
                api:
                  command: [/opt/example/server, --verbose]
                  workingDir: /opt/example
                  healthUrl: http://localhost:9100/status
                  healthTimeoutSeconds: 12
                  healthIntervalMillis: 400
                  environment:
                    MODE: test
                """);

        AppSpec app = config.toAppSpecs().getFirst();

        assertEquals(1, config.toAppSpecs().size());
        assertEquals("api", app.name());
        assertEquals(List.of("/opt/example/server", "--verbose"), app.command());
        assertEquals(Path.of("/opt/example"), app.workingDir());
        assertEquals(Map.of("MODE", "test"), app.environment());
        assertEquals(new HealthCheck(HealthCheck.Kind.TCP, URI.create("http://localhost:9100/status"),
                Duration.ofSeconds(12), Duration.ofMillis(400)), app.health());
        assertEquals(URI.create("http://localhost:9100"), app.baseUrl());
        assertEquals(Duration.ofSeconds(5), app.stopGrace());
        assertEquals(List.of(), app.dependsOn());
        assertNull(app.envFile());
    }

    @Test
    void legacyApiMatchesTheLegacyProcessSpec() throws IOException {
        FrameworkConfig config = load("""
                api:
                  command: [/opt/example/server]
                  healthUrl: http://localhost:9101/
                  healthTimeoutSeconds: 9
                  healthIntervalMillis: 300
                  environment:
                    MODE: test
                """);

        AppSpec app = config.toAppSpecs().getFirst();

        assertEquals(config.toApiProcessSpec().command(), app.command());
        assertEquals(config.toApiProcessSpec().healthUrl(), app.health().url());
        assertEquals(config.toApiProcessSpec().healthTimeout(), app.health().timeout());
        assertEquals(config.toApiProcessSpec().healthInterval(), app.health().interval());
        assertEquals(config.toApiProcessSpec().environment(), app.environment());
    }

    @Test
    void appsSectionMapsEveryField() throws IOException {
        FrameworkConfig config = load("""
                apps:
                  orders:
                    command: [/opt/orders/server]
                    workingDir: /opt/orders
                    envFile: /opt/orders/.env
                    environment: { PORT: "8081" }
                    dbEnv: { ORDERS_DB: orders_main }
                    baseUrl: http://localhost:8081/
                    healthPath: health
                    healthTimeout: 20
                    healthIntervalMillis: 100
                    stopGraceSeconds: 2
                  billing:
                    command: [/opt/billing/server]
                    baseUrl: http://localhost:8082
                    dependsOn: [orders]
                """);

        List<AppSpec> specs = config.toAppSpecs();

        assertEquals(List.of("orders", "billing"), specs.stream().map(AppSpec::name).toList());
        AppSpec orders = specs.get(0);
        assertEquals(Path.of("/opt/orders"), orders.workingDir());
        assertEquals(Path.of("/opt/orders/.env"), orders.envFile());
        assertEquals(Map.of("PORT", "8081"), orders.environment());
        assertEquals(Map.of("ORDERS_DB", "orders_main"), orders.dbEnv());
        assertEquals(URI.create("http://localhost:8081/"), orders.baseUrl());
        assertEquals(new HealthCheck(HealthCheck.Kind.HTTP, URI.create("http://localhost:8081/health"),
                Duration.ofSeconds(20), Duration.ofMillis(100)), orders.health());
        assertEquals(Duration.ofSeconds(2), orders.stopGrace());
        AppSpec billing = specs.get(1);
        assertEquals(new HealthCheck(HealthCheck.Kind.HTTP, URI.create("http://localhost:8082/"),
                Duration.ofSeconds(30), Duration.ofMillis(250)), billing.health());
        assertEquals(List.of("orders"), billing.dependsOn());
    }

    @Test
    void legacyApiAndAppsAreTreatedAsOneSetOfApps() throws IOException {
        FrameworkConfig config = load("""
                api:
                  command: [/opt/api/server]
                apps:
                  worker:
                    command: [/opt/worker/server]
                    baseUrl: http://localhost:9000
                    dependsOn: [api]
                """);

        assertEquals(List.of("api", "worker"), config.toAppSpecs().stream().map(AppSpec::name).toList());
    }

    @Test
    void rejectsApiTogetherWithAppsApi() throws IOException {
        FrameworkConfig config = load("""
                api:
                  command: [/opt/api/server]
                apps:
                  api:
                    command: [/opt/other/server]
                    baseUrl: http://localhost:9000
                """);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, config::toAppSpecs);

        assertTrue(error.getMessage().contains("both 'api' and 'apps.api'"), error.getMessage());
    }

    @Test
    void rejectsUnknownDependsOnName() throws IOException {
        FrameworkConfig config = load("""
                apps:
                  orders:
                    command: [/opt/orders/server]
                    baseUrl: http://localhost:8081
                    dependsOn: [biling]
                """);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, config::toAppSpecs);

        assertEquals("App 'orders' depends on unknown app 'biling'", error.getMessage());
    }

    @Test
    void rejectsDependencyCycle() throws IOException {
        FrameworkConfig config = load("""
                apps:
                  orders:
                    command: [/opt/orders/server]
                    baseUrl: http://localhost:8081
                    dependsOn: [billing]
                  billing:
                    command: [/opt/billing/server]
                    baseUrl: http://localhost:8082
                    dependsOn: [orders]
                """);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, config::toAppSpecs);

        assertEquals("Dependency cycle between apps: orders -> billing -> orders", error.getMessage());
    }

    @Test
    void rejectsAppWithoutCommandAndAppWithoutBaseUrlNamingTheApp() throws IOException {
        IllegalArgumentException noCommand = assertThrows(IllegalArgumentException.class, () -> load("""
                apps:
                  orders:
                    baseUrl: http://localhost:8081
                """).toAppSpecs());
        IllegalArgumentException noBaseUrl = assertThrows(IllegalArgumentException.class, () -> load("""
                apps:
                  orders:
                    command: [/opt/orders/server]
                """).toAppSpecs());

        assertEquals("apps.orders: command is required", noCommand.getMessage());
        assertEquals("apps.orders: baseUrl is required", noBaseUrl.getMessage());
    }

    @Test
    void appsLoadFromTomlAndJsonLikeFromYaml() throws IOException {
        Path toml = Files.writeString(directory.resolve("ato.toml"), """
                [apps.orders]
                command = ["/opt/orders/server"]
                baseUrl = "http://localhost:8081"
                dependsOn = ["billing"]
                [apps.orders.environment]
                PORT = "8081"
                [apps.billing]
                command = ["/opt/billing/server"]
                baseUrl = "http://localhost:8082"
                """);
        Path json = Files.writeString(directory.resolve("ato.json"), """
                {"apps": {
                  "orders": {"command": ["/opt/orders/server"], "baseUrl": "http://localhost:8081",
                             "dependsOn": ["billing"], "environment": {"PORT": "8081"}},
                  "billing": {"command": ["/opt/billing/server"], "baseUrl": "http://localhost:8082"}}}
                """);

        for (Path file : List.of(toml, json)) {
            List<AppSpec> specs = new FrameworkConfigLoader(Map.of()).load(file).toAppSpecs();

            assertEquals(Set.of("orders", "billing"), specs.stream().map(AppSpec::name).collect(Collectors.toSet()), file.toString());
            AppSpec orders = specs.stream().filter(spec -> spec.name().equals("orders")).findFirst().orElseThrow();
            assertEquals(Map.of("PORT", "8081"), orders.environment(), file.toString());
            assertEquals(List.of("billing"), orders.dependsOn(), file.toString());
        }
    }

    private FrameworkConfig load(String yaml) throws IOException {
        Path file = Files.writeString(directory.resolve("ato-" + System.nanoTime() + ".yml"), yaml);
        return new FrameworkConfigLoader(Map.of()).load(file);
    }
}
