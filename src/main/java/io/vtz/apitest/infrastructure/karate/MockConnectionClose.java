package io.vtz.apitest.infrastructure.karate;

import io.karatelabs.core.MockConfig;
import io.karatelabs.core.MockServer;

import java.util.LinkedHashMap;
import java.util.Map;

final class MockConnectionClose {
    private static final String HEADER = "Connection";
    private static final String VALUE = "close";

    private MockConnectionClose() {
    }

    static void apply(int port, MockServer server) {
        MockRequestLock.withLock(port, server, () -> {
            MockConfig config = server.getHandler().getConfig();
            Map<String, Object> headers = new LinkedHashMap<>();
            if (config.getResponseHeaders() != null) {
                headers.putAll(config.getResponseHeaders());
            }
            if (headers.keySet().stream().noneMatch(HEADER::equalsIgnoreCase)) {
                headers.put(HEADER, VALUE);
            }
            config.setResponseHeaders(headers);
            return null;
        });
    }
}
