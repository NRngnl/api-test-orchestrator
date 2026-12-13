package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.application.port.MockServerPort;
import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MockServerFacadeTest {
    @Test
    void mapOptionsDefaultToV2FriendlyMockFlags() {
        RecordingMockServerPort port = new RecordingMockServerPort();
        MockServerFacade facade = new MockServerFacade(port);

        facade.start(Map.of("mock", "classpath:aws/sqs-success.feature", "port", 39992));

        assertEquals("classpath:aws/sqs-success.feature", port.lastSpec.feature());
        assertEquals(39992, port.lastSpec.port());
        assertTrue(port.lastSpec.javaBridgeEnabled());
        assertTrue(port.lastSpec.requestExpressionsEnabled());
    }

    @Test
    void startDelegatesToPortWithoutEvicting() {
        RecordingMockServerPort port = new RecordingMockServerPort();
        port.runningServers = List.of(new RunningMockServer(
                "old-server",
                "classpath:old.feature",
                39992,
                true,
                "https://localhost:39992"));
        MockServerFacade facade = new MockServerFacade(port);

        facade.start(Map.of("mock", "classpath:new.feature", "port", 39992, "ssl", true));

        assertEquals(List.of("start:39992"), port.events);
        assertEquals("classpath:new.feature", port.lastSpec.feature());
    }

    @Test
    void sslMocksUseDefaultCertificatePathsFromEnvironmentWhenOptionsOmitThem() {
        RecordingMockServerPort port = new RecordingMockServerPort();
        MockServerFacade facade = new MockServerFacade(port, Map.of(
                "ATO_MOCK_SSL_CERT_PATH", "/app/mock.crt",
                "ATO_MOCK_SSL_KEY_PATH", "/app/mock.key"));

        facade.start(Map.of("mock", "classpath:new.feature", "port", 39992, "ssl", true));

        assertEquals("/app/mock.crt", port.lastSpec.certPath());
        assertEquals("/app/mock.key", port.lastSpec.keyPath());
    }

    @Test
    void explicitSslCertificateOptionsOverrideEnvironmentDefaults() {
        RecordingMockServerPort port = new RecordingMockServerPort();
        MockServerFacade facade = new MockServerFacade(port, Map.of(
                "ATO_MOCK_SSL_CERT_PATH", "/app/default.crt",
                "ATO_MOCK_SSL_KEY_PATH", "/app/default.key"));

        facade.start(Map.of(
                "mock", "classpath:new.feature",
                "port", 39992,
                "ssl", true,
                "cert", "/custom/mock.crt",
                "key", "/custom/mock.key"));

        assertEquals("/custom/mock.crt", port.lastSpec.certPath());
        assertEquals("/custom/mock.key", port.lastSpec.keyPath());
    }

    @Test
    void startsCarryConfiguredStopModeAndKeepAliveIntoEverySpec() {
        RecordingMockServerPort port = new RecordingMockServerPort();
        MockServerFacade facade = new MockServerFacade(port, StopMode.WAIT, true);

        facade.start(Map.of("mock", "classpath:new.feature", "port", 39992));
        assertEquals(StopMode.WAIT, port.lastSpec.stopMode());
        assertTrue(port.lastSpec.keepAlive());

        facade.start("classpath:dynamic.feature");
        assertEquals(StopMode.WAIT, port.lastSpec.stopMode());
        assertTrue(port.lastSpec.keepAlive());
    }

    @Test
    void startsDefaultToFastStopModeAndConnectionClose() {
        RecordingMockServerPort port = new RecordingMockServerPort();
        MockServerFacade facade = new MockServerFacade(port);

        facade.start(Map.of("mock", "classpath:new.feature", "port", 39992));

        assertEquals(StopMode.FAST, port.lastSpec.stopMode());
        assertFalse(port.lastSpec.keepAlive());
    }

    @Test
    void reservePortsDelegatesToPort() {
        RecordingMockServerPort port = new RecordingMockServerPort();
        MockServerFacade facade = new MockServerFacade(port);

        facade.reservePorts(List.of(39990, 39991));

        assertEquals(List.of(39990, 39991), port.reservedPorts);
    }

    @Test
    void looksUpEnvironmentVariablesOnlyWhenSslOptionsOmitCertificates() {
        RecordingMockServerPort port = new RecordingMockServerPort();
        List<String> lookedUp = new ArrayList<>();
        MockServerFacade facade = new MockServerFacade(
                port,
                key -> {
                    lookedUp.add(key);
                    return "/env/" + key;
                },
                StopMode.FAST,
                false);

        facade.start(Map.of("mock", "classpath:plain.feature", "port", 39992));
        facade.start("classpath:dynamic.feature");
        facade.start(Map.of(
                "mock", "classpath:explicit-tls.feature",
                "port", 39993,
                "ssl", true,
                "cert", "/explicit/mock.crt",
                "key", "/explicit/mock.key"));

        assertEquals(List.of(), lookedUp);

        facade.start(Map.of("mock", "classpath:env-tls.feature", "port", 39994, "ssl", true));

        assertEquals(List.of("ATO_MOCK_SSL_CERT_PATH", "ATO_MOCK_SSL_KEY_PATH"), lookedUp);
        assertEquals("/env/ATO_MOCK_SSL_CERT_PATH", port.lastSpec.certPath());
        assertEquals("/env/ATO_MOCK_SSL_KEY_PATH", port.lastSpec.keyPath());
    }

    private static class RecordingMockServerPort implements MockServerPort {
        private MockServerSpec lastSpec;
        private List<RunningMockServer> runningServers = List.of();
        private final List<String> events = new ArrayList<>();
        private final List<Integer> reservedPorts = new ArrayList<>();

        @Override
        public void reservePorts(Collection<Integer> ports) {
            reservedPorts.addAll(ports);
        }

        @Override
        public RunningMockServer start(MockServerSpec spec) {
            this.lastSpec = spec;
            events.add("start:" + spec.port());
            return new RunningMockServer("id", spec.feature(), 0, false, "http://localhost");
        }

        @Override
        public void stop(String id) {
            events.add("stop:" + id);
        }

        @Override
        public void stopAll() {
        }

        @Override
        public List<RunningMockServer> runningServers() {
            return runningServers;
        }
    }
}
