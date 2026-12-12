package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.util.TimeValue;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KarateMockServerRegistryConnectionTest {
    private static final String SIMPLE = feature("simple-mock.feature");
    private static final String OWN_HEADERS = feature("own-headers-mock.feature");
    private static final String OWN_CONNECTION = feature("own-connection-mock.feature");

    @Test
    void mockClosesTheConnectionAfterEachResponseByDefault() throws Exception {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer running = registry.start(spec(SIMPLE, availablePort(), false));

            assertEquals(List.of("close"), connectionHeaders(running.port()));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void featureResponseHeadersSurviveNextToConnectionClose() throws Exception {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer running = registry.start(spec(OWN_HEADERS, availablePort(), false));

            HttpResponse<String> response = get(running.port(), "/health");

            assertEquals("kept", response.headers().firstValue("X-Own").orElseThrow());
            assertEquals(List.of("close"), response.headers().allValues("Connection"));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void scenarioResponseHeadersSurviveNextToConnectionClose() throws Exception {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer running = registry.start(spec(OWN_HEADERS, availablePort(), false));

            HttpResponse<String> response = get(running.port(), "/scoped");

            assertEquals("kept", response.headers().firstValue("X-Scoped").orElseThrow());
            assertEquals(List.of("close"), response.headers().allValues("Connection"));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void featureOwnConnectionHeaderWinsOverTheDefaultRegardlessOfCase() throws Exception {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer running = registry.start(spec(OWN_CONNECTION, availablePort(), false));

            assertEquals(List.of("keep-alive"), connectionHeaders(running.port()));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void keepAliveConfigurationAddsNoConnectionCloseHeader() throws Exception {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer running = registry.start(spec(SIMPLE, availablePort(), true));

            assertFalse(connectionHeaders(running.port()).contains("close"));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void restartOnTheSameFixedPortServesTheSecondCallFromOnePooledClient() throws Exception {
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try (CloseableHttpClient client = pooledClientWithoutRevalidation()) {
            RunningMockServer first = registry.start(spec(SIMPLE, port, false));
            assertEquals(200, status(client, port));
            registry.stop(first.id());
            registry.start(spec(SIMPLE, port, false));

            assertEquals(200, status(client, port));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void restartOnTheSameFixedPortFailsTheSecondCallFromOnePooledClientWhenMockKeepsConnectionsAlive() throws Exception {
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try (CloseableHttpClient client = pooledClientWithoutRevalidation()) {
            RunningMockServer first = registry.start(spec(SIMPLE, port, true));
            assertEquals(200, status(client, port));
            registry.stop(first.id());
            registry.start(spec(SIMPLE, port, true));

            assertThrows(IOException.class, () -> status(client, port));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void unmatched404ResponseCarriesConnectionCloseByDefault() throws Exception {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer running = registry.start(spec(SIMPLE, availablePort(), false));

            HttpResponse<String> response = get(running.port(), "/missing");

            assertEquals(404, response.statusCode());
            assertEquals(List.of("close"), response.headers().allValues("Connection"));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void failingScenario500ResponseCarriesConnectionCloseByDefault(@TempDir Path tempDir) throws Exception {
        Path failing = Files.writeString(tempDir.resolve("fail-mock.feature"), """
                Feature: failing mock
                Scenario: pathMatches('/boom')
                * eval karate.fail('boom')
                """);
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer running = registry.start(spec(failing.toString(), availablePort(), false));

            HttpResponse<String> response = get(running.port(), "/boom");

            assertEquals(500, response.statusCode());
            assertEquals(List.of("close"), response.headers().allValues("Connection"));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void corsPreflightResponseCarriesConnectionCloseByDefault() throws Exception {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            RunningMockServer running = registry.start(spec(SIMPLE, availablePort(), false));
            HttpRequest preflight = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + running.port() + "/health"))
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                    .header("Origin", "http://example.com")
                    .header("Access-Control-Request-Method", "GET")
                    .build();

            HttpResponse<String> response = client.send(preflight, HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertEquals(List.of("close"), response.headers().allValues("Connection"));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void expect100ContinuePostSucceedsAndClosesFinalResponse(@TempDir Path tempDir) throws Exception {
        Path echo = Files.writeString(tempDir.resolve("echo-mock.feature"), """
                Feature: echo mock
                Scenario: pathMatches('/echo') && methodIs('post')
                * def response = { received: '#(request.payload)' }
                """);
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            RunningMockServer running = registry.start(spec(echo.toString(), availablePort(), false));
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + running.port() + "/echo"))
                    .expectContinue(true)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"payload\":\"hello-100-continue\"}"))
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("hello-100-continue"));
            assertEquals(List.of("close"), response.headers().allValues("Connection"));
        } finally {
            registry.stopAll();
        }
    }

    private static CloseableHttpClient pooledClientWithoutRevalidation() {
        ConnectionConfig neverRevalidate = ConnectionConfig.custom()
                .setValidateAfterInactivity(TimeValue.NEG_ONE_MILLISECOND)
                .build();
        return HttpClients.custom()
                .disableAutomaticRetries()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDefaultConnectionConfig(neverRevalidate)
                        .build())
                .build();
    }

    private static List<String> connectionHeaders(int port) throws IOException, InterruptedException {
        return get(port, "/health").headers().allValues("Connection");
    }

    private static HttpResponse<String> get(int port, String path) throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            return client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    private static int status(CloseableHttpClient client, int port) throws IOException {
        return client.execute(new HttpGet("http://127.0.0.1:" + port + "/health"), response -> {
            EntityUtils.consume(response.getEntity());
            return response.getCode();
        });
    }

    private static MockServerSpec spec(String feature, int port, boolean keepAlive) {
        return new MockServerSpec(feature, port, false, null, null, null, true, true, Map.of(), StopMode.FAST, keepAlive);
    }

    private static String feature(String name) {
        return Path.of("src/test/resources/mock/" + name).toAbsolutePath().toString();
    }

    private static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
