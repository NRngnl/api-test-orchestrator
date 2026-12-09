package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AppsFacadeTest {
    @Test
    void urlReturnsTheConfiguredBaseUrlOfEachApp() {
        FrameworkConfig config = config();

        try (ApiTestOrchestrator ato = new ApiTestOrchestrator(config)) {
            assertEquals("http://localhost:8081", ato.apps().url("orders"));
            assertEquals("http://localhost:8082/base", ato.apps().url("billing"));
            assertEquals(List.of("orders", "billing"), ato.apps().names());
        }
    }

    @Test
    void facadesRebuiltFromTheSameConfigAnswerTheSame() {
        FrameworkConfig config = config();

        try (ApiTestOrchestrator first = new ApiTestOrchestrator(config);
             ApiTestOrchestrator second = new ApiTestOrchestrator(config)) {
            assertEquals(first.apps().url("billing"), second.apps().url("billing"));
        }
    }

    @Test
    void legacyApiIsReachableByItsOrigin() {
        FrameworkConfig config = new FrameworkConfig();
        config.api.command = List.of("/opt/api/server");
        config.api.healthUrl = "http://localhost:9100/status";

        try (ApiTestOrchestrator ato = new ApiTestOrchestrator(config)) {
            assertEquals("http://localhost:9100", ato.apps().url("api"));
        }
    }

    @Test
    void unknownAppIsRejectedNamingIt() {
        try (ApiTestOrchestrator ato = new ApiTestOrchestrator(config())) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> ato.apps().url("shipping"));

            assertEquals("App is not configured: shipping", error.getMessage());
        }
    }

    private static FrameworkConfig config() {
        FrameworkConfig config = new FrameworkConfig();
        config.apps.put("orders", app("http://localhost:8081"));
        config.apps.put("billing", app("http://localhost:8082/base"));
        return config;
    }

    private static FrameworkConfig.App app(String baseUrl) {
        FrameworkConfig.App app = new FrameworkConfig.App();
        app.command = List.of("/opt/app/server");
        app.baseUrl = baseUrl;
        return app;
    }
}
