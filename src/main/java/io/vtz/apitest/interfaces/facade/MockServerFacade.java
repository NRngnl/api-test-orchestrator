package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.application.port.MockServerPort;
import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public class MockServerFacade {
    private static final String DEFAULT_CERT_ENV = "ATO_MOCK_SSL_CERT_PATH";
    private static final String DEFAULT_KEY_ENV = "ATO_MOCK_SSL_KEY_PATH";

    private final MockServerPort mockServers;
    private final Function<String, String> envLookup;
    private final StopMode stopMode;
    private final boolean keepAlive;

    public MockServerFacade(MockServerPort mockServers) {
        this(mockServers, StopMode.FAST, false);
    }

    public MockServerFacade(MockServerPort mockServers, StopMode stopMode, boolean keepAlive) {
        this(mockServers, System::getenv, stopMode, keepAlive);
    }

    MockServerFacade(MockServerPort mockServers, Map<String, String> variables) {
        this(mockServers, variables, StopMode.FAST, false);
    }

    MockServerFacade(MockServerPort mockServers, Map<String, String> variables, StopMode stopMode, boolean keepAlive) {
        this(mockServers, mapLookup(variables), stopMode, keepAlive);
    }

    MockServerFacade(
            MockServerPort mockServers,
            Function<String, String> envLookup,
            StopMode stopMode,
            boolean keepAlive) {
        this.mockServers = mockServers;
        this.envLookup = envLookup == null ? key -> null : envLookup;
        this.stopMode = stopMode == null ? StopMode.FAST : stopMode;
        this.keepAlive = keepAlive;
    }

    public RunningMockServer start(Map<String, Object> options) {
        return mockServers.start(toSpec(options, envLookup, stopMode, keepAlive));
    }

    public RunningMockServer start(String feature) {
        return mockServers.start(MockServerSpec.dynamicPort(feature, stopMode, keepAlive));
    }

    public void stop(String id) {
        mockServers.stop(id);
    }

    public void stopAll() {
        mockServers.stopAll();
    }

    public List<RunningMockServer> runningServers() {
        return mockServers.runningServers();
    }

    public void reservePorts(Collection<Integer> ports) {
        mockServers.reservePorts(ports);
    }

    public void setVariable(int port, String key, Object value) {
        mockServers.setVariable(port, key, value);
    }

    public Object getVariable(int port, String key) {
        return mockServers.getVariable(port, key);
    }

    private static Function<String, String> mapLookup(Map<String, String> variables) {
        if (variables == null || variables.isEmpty()) {
            return key -> null;
        }
        Map<String, String> copy = Map.copyOf(variables);
        return copy::get;
    }

    private static MockServerSpec toSpec(
            Map<String, Object> options, Function<String, String> envLookup, StopMode stopMode, boolean keepAlive) {
        String feature = string(options.getOrDefault("feature", options.get("mock")));
        int port = integer(options.get("port"), 0);
        boolean ssl = bool(options.get("ssl"), false);
        String certPath = string(options.get("certPath"));
        if (certPath == null) {
            certPath = string(options.get("cert"));
        }
        String keyPath = string(options.get("keyPath"));
        if (keyPath == null) {
            keyPath = string(options.get("key"));
        }
        if (ssl) {
            if (certPath == null || certPath.isBlank()) {
                certPath = string(envLookup.apply(DEFAULT_CERT_ENV));
            }
            if (keyPath == null || keyPath.isBlank()) {
                keyPath = string(envLookup.apply(DEFAULT_KEY_ENV));
            }
        }
        String pathPrefix = string(options.get("pathPrefix"));
        boolean javaBridgeEnabled = bool(options.get("javaBridgeEnabled"), true);
        boolean requestExpressionsEnabled = bool(options.get("requestExpressionsEnabled"), true);
        Object args = options.get("args");
        Map<String, Object> argMap = args instanceof Map<?, ?> map
                ? map.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                entry -> String.valueOf(entry.getKey()),
                Map.Entry::getValue))
                : Map.of();
        return new MockServerSpec(
                feature,
                port,
                ssl,
                certPath,
                keyPath,
                pathPrefix,
                javaBridgeEnabled,
                requestExpressionsEnabled,
                argMap,
                stopMode,
                keepAlive);
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int integer(Object value, int defaultValue) {
        return value instanceof Number number ? number.intValue() : defaultValue;
    }

    private static boolean bool(Object value, boolean defaultValue) {
        return value instanceof Boolean bool ? bool : defaultValue;
    }
}
