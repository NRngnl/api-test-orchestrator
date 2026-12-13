package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiTestOrchestratorTest {
    @Test
    void sharesMockServerRegistryAcrossInstancesSoFixedPortsCanBeReplaced() throws IOException {
        int port = availablePort();
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        Map<String, Object> mockOptions = Map.of("feature", feature, "port", port);

        try (ApiTestOrchestrator first = new ApiTestOrchestrator(new FrameworkConfig());
             ApiTestOrchestrator second = new ApiTestOrchestrator(new FrameworkConfig())) {
            first.mocks().start(mockOptions);
            RunningMockServer replacement = second.mocks().start(mockOptions);

            assertEquals(port, replacement.port());
            assertEquals(1, second.mocks().runningServers().size());
            assertEquals(replacement.id(), second.mocks().runningServers().getFirst().id());
        }
    }

    @Test
    void preReservesConfiguredMockPortsSoFixedPortCanStartCleanly() throws IOException {
        int port = availablePort();
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        FrameworkConfig config = new FrameworkConfig();
        config.karate.mockPorts = List.of(port);

        try (ApiTestOrchestrator orchestrator = new ApiTestOrchestrator(config)) {
            RunningMockServer started = orchestrator.mocks().start(Map.of("feature", feature, "port", port));

            assertEquals(port, started.port());
            assertEquals(1, orchestrator.mocks().runningServers().size());
        }
    }

    @Test
    void lazilyInitializesProcessFacadeAndDelegatesHelpersExecCmd() {
        try (ApiTestOrchestrator orchestrator = new ApiTestOrchestrator(new FrameworkConfig())) {
            assertFalse(orchestrator.isProcessFacadeInitialized());
            FeatureBridge helpers = orchestrator.helpers();
            assertFalse(orchestrator.isProcessFacadeInitialized());

            String output = helpers.execCmd(Map.of("args", List.of("/bin/sh", "-c", "echo ready"))).output().trim();

            assertEquals("ready", output);
            assertTrue(orchestrator.isProcessFacadeInitialized());
        }
    }

    private static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
