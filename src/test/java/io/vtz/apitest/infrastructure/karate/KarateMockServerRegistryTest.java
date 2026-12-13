package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class KarateMockServerRegistryTest {
    private static final long TIME_WAIT_BOUND_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final long UNREACHABLE_WAIT_CAP_MILLIS = 600_000;

    @Test
    void releasesExistingFixedPortBeforeStartingReplacement() throws IOException {
        int port = availablePort();
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();

        try {
            RunningMockServer first = registry.start(spec(feature, port));
            RunningMockServer replacement = registry.start(spec(feature, port));

            assertEquals(port, replacement.port());
            assertNotEquals(first.id(), replacement.id());
            assertEquals(1, registry.runningServers().size());
            assertEquals(replacement.id(), registry.runningServers().getFirst().id());
        } finally {
            registry.stopAll();
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void startFailsFastWhenPortHasActiveListener() throws IOException {
        int port = availablePort();
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        KarateMockServerRegistry registry = new KarateMockServerRegistry(new MockPortGate(UNREACHABLE_WAIT_CAP_MILLIS));

        try (ServerSocket blocker = new ServerSocket(port)) {
            IllegalStateException error =
                    assertThrows(IllegalStateException.class, () -> registry.start(spec(feature, port)));

            assertTrue(error.getMessage().contains("active listener"), error.getMessage());
            assertEquals(0, registry.runningServers().size());
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void concurrentStartsOnSamePortLeaveExactlyOneServer() throws Exception {
        int port = availablePort();
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();

        int threadCount = 4;
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        try {
            List<Future<RunningMockServer>> futures = new ArrayList<>();
            for (int i = 0; i < threadCount; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return registry.start(spec(feature, port));
                }));
            }
            for (Future<RunningMockServer> future : futures) {
                future.get();
            }
            assertEquals(1, registry.runningServers().size());
            assertEquals(port, registry.runningServers().getFirst().port());
        } finally {
            pool.shutdownNow();
            registry.stopAll();
        }
    }

    @Test
    void setThenGetVariableRoundTrips() throws IOException {
        int port = availablePort();
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();

        try {
            registry.start(spec(feature, port));

            registry.setVariable(port, "mockMode", "fail");

            assertEquals("fail", registry.getVariable(port, "mockMode"));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void timeWaitPortIsNotClassifiedAsActiveListener() throws IOException {
        int port;
        try (ServerSocket server = new ServerSocket(0)) {
            port = server.getLocalPort();
            try (Socket client = new Socket("127.0.0.1", port)) {
                Socket accepted = server.accept();
                accepted.close();
            }
        }
        OptionalInt timeWaitSockets = awaitTimeWaitSocket(port);
        assumeTrue(timeWaitSockets.isPresent(), "socket tables are not readable");
        assertTrue(timeWaitSockets.getAsInt() > 0, "the closed connection left no TIME_WAIT socket on the port");
        assertFalse(MockPortProbe.hasActiveListener(port),
                "TIME_WAIT must not be misclassified as an active listener");
    }

    @Test
    void fixedPortSupersedeHotSwapsHandlerInPlaceWithoutClosingKeepAliveConnection(@TempDir Path tempDir) throws Exception {
        Path firstFeature = Files.writeString(tempDir.resolve("first.feature"), """
                Feature: first
                Scenario: pathMatches('/version')
                * def response = { version: 'first' }
                """);
        Path secondFeature = Files.writeString(tempDir.resolve("second.feature"), """
                Feature: second
                Scenario: pathMatches('/version')
                * def response = { version: 'second' }
                """);
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer first = registry.start(new MockServerSpec(
                    firstFeature.toString(), port, false, null, null, null, true, true, Map.of(), StopMode.FAST, true));
            try (Socket persistent = new Socket("127.0.0.1", port)) {
                persistent.setSoTimeout(5_000);
                String firstBody = sendKeepAliveGet(persistent, "/version");
                assertTrue(firstBody.contains("first"), firstBody);

                RunningMockServer second = registry.start(new MockServerSpec(
                        secondFeature.toString(), port, false, null, null, null, true, true, Map.of(), StopMode.FAST, true));

                assertNotEquals(first.id(), second.id());
                assertEquals(1, registry.runningServers().size());
                assertEquals(second.id(), registry.runningServers().getFirst().id());

                String secondBody = sendKeepAliveGet(persistent, "/version");
                assertTrue(secondBody.contains("second"), secondBody);

                registry.stop(first.id());
                assertEquals(1, registry.runningServers().size());
            }
        } finally {
            registry.stopAll();
            registry.closeReservations();
        }
    }

    @Test
    void fixedPortStartDoesNotEvictRunningDynamicPortMock() {
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            RunningMockServer dynamic = registry.start(MockServerSpec.dynamicPort(feature, StopMode.FAST, false));

            IllegalStateException error = assertThrows(
                    IllegalStateException.class, () -> registry.start(spec(feature, dynamic.port())));

            assertTrue(error.getMessage().contains("dynamic-port"), error.getMessage());
            assertEquals(List.of(dynamic.id()), registry.runningServers().stream().map(RunningMockServer::id).toList());
        } finally {
            registry.stopAll();
            registry.closeReservations();
        }
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void startFailsFastWhenIpv6LoopbackHasActiveListener() throws IOException {
        int port = availablePort();
        ServerSocket ipv6Listener;
        try {
            ipv6Listener = new ServerSocket();
            ipv6Listener.bind(new InetSocketAddress("::1", port));
        } catch (IOException ipv6Unavailable) {
            assumeTrue(false, "IPv6 loopback unavailable: " + ipv6Unavailable.getMessage());
            return;
        }
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        KarateMockServerRegistry registry = new KarateMockServerRegistry(new MockPortGate(UNREACHABLE_WAIT_CAP_MILLIS));
        try (ipv6Listener) {
            IllegalStateException error =
                    assertThrows(IllegalStateException.class, () -> registry.start(spec(feature, port)));

            assertTrue(error.getMessage().contains("active listener"), error.getMessage());
            assertEquals(0, registry.runningServers().size());
        } finally {
            registry.stopAll();
            registry.closeReservations();
        }
    }

    @Test
    void preservesPathPrefixQueryParamsHeadersAndRequestBody(@TempDir Path tempDir) throws Exception {
        Path feature = Files.writeString(tempDir.resolve("echo.feature"), """
                Feature: echo
                Scenario: pathMatches('/items') && methodIs('post')
                * def responseHeaders = { 'X-Tag': ['one', 'two'] }
                * def response = { query: '#(requestParams.q[0])', body: '#(request.name)', hdr: '#(requestHeaders["X-Client"][0])', multi: '#(requestHeaders["X-Multi"])' }
                """);
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            RunningMockServer running = registry.start(new MockServerSpec(
                    feature.toString(), 0, false, null, null, "/api", true, true, Map.of(), StopMode.FAST, false));
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + running.port() + "/api/items?q=hello"))
                    .header("Content-Type", "application/json")
                    .header("X-Client", "ato")
                    .header("X-Multi", "first")
                    .header("X-Multi", "second")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"widget\"}"))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("\"query\":\"hello\""), response.body());
            assertTrue(response.body().contains("\"body\":\"widget\""), response.body());
            assertTrue(response.body().contains("\"hdr\":\"ato\""), response.body());
            assertTrue(response.body().contains("\"multi\":[\"first\",\"second\"]"), response.body());
            assertEquals(List.of("one", "two"), response.headers().allValues("X-Tag"));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void keepAliveConnectionAnswersPipelinedRequestsInStrictOrder(@TempDir Path tempDir) throws Exception {
        Path feature = Files.writeString(tempDir.resolve("pipeline.feature"), """
                Feature: pipeline
                Scenario: pathMatches('/seq/{n}')
                * def responseDelay = pathParams.n == '1' ? 40 : 0
                * def response = { seq: '#(pathParams.n)' }
                """);
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            registry.start(new MockServerSpec(
                    feature.toString(), port, false, null, null, null, true, true, Map.of(), StopMode.FAST, true));
            try (Socket persistent = new Socket("127.0.0.1", port)) {
                persistent.setSoTimeout(5_000);
                String pipelined = "GET /seq/1 HTTP/1.1\r\nHost: localhost\r\nConnection: keep-alive\r\n\r\n"
                        + "GET /seq/2 HTTP/1.1\r\nHost: localhost\r\nConnection: keep-alive\r\n\r\n"
                        + "GET /seq/3 HTTP/1.1\r\nHost: localhost\r\nConnection: keep-alive\r\n\r\n";
                persistent.getOutputStream().write(pipelined.getBytes(StandardCharsets.US_ASCII));
                persistent.getOutputStream().flush();

                assertTrue(readHttpResponseBody(persistent.getInputStream()).contains("\"seq\":\"1\""));
                assertTrue(readHttpResponseBody(persistent.getInputStream()).contains("\"seq\":\"2\""));
                assertTrue(readHttpResponseBody(persistent.getInputStream()).contains("\"seq\":\"3\""));
            }
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void ephemeralMocksDoNotLeakPortLocksOrRunListenerGoneProbeAndColdFixedPortBindsOptimistically() throws IOException {
        String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
        AtomicInteger awaitBindableCalls = new AtomicInteger();
        AtomicInteger awaitListenerGoneCalls = new AtomicInteger();
        MockPortGate countingGate = new MockPortGate() {
            @Override
            void awaitBindable(int port, BooleanSupplier aborted) {
                awaitBindableCalls.incrementAndGet();
                super.awaitBindable(port, aborted);
            }

            @Override
            void awaitListenerGone(int port) {
                awaitListenerGoneCalls.incrementAndGet();
                super.awaitListenerGone(port);
            }
        };
        KarateMockServerRegistry registry = new KarateMockServerRegistry(countingGate);
        try {
            for (int i = 0; i < 32; i++) {
                RunningMockServer dynamic = registry.start(MockServerSpec.dynamicPort(feature, StopMode.FAST, false));
                registry.stop(dynamic.id());
                assertTrue(MockPortProbe.isConnectRefused(dynamic.port()));
                assertTrue(MockPortProbe.isPortFree(dynamic.port()));
            }
            assertEquals(0, registry.portLockCount());
            assertEquals(0, awaitListenerGoneCalls.get());
            assertEquals(0, awaitBindableCalls.get());

            int fixedPort = availablePort();
            RunningMockServer fixed = registry.start(spec(feature, fixedPort));
            assertEquals(1, registry.portLockCount());
            assertEquals(0, awaitBindableCalls.get());

            registry.stop(fixed.id());
            assertEquals(1, awaitListenerGoneCalls.get());
        } finally {
            registry.stopAll();
            registry.closeReservations();
        }
    }

    @Test
    void boundsFeatureCacheSizeAndAvoidsGlobalEventExecutorThread(@TempDir Path tempDir) throws IOException {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            for (int i = 0; i < 70; i++) {
                Path feature = Files.writeString(tempDir.resolve("bounded-" + i + ".feature"), """
                        Feature: bounded-%d
                        Scenario: pathMatches('/ok')
                        * def response = { id: %d }
                        """.formatted(i, i));
                NettyMockServer.prepare(MockServerSpec.dynamicPort(feature.toString(), StopMode.FAST, false))
                        .handler()
                        .releaseHttpClientsIfIdle();
            }
            assertTrue(NettyMockServer.featureCacheSize() <= 64,
                    "expected feature cache <= 64, got " + NettyMockServer.featureCacheSize());

            String feature = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
            RunningMockServer running = registry.start(MockServerSpec.dynamicPort(feature, StopMode.FAST, false));
            registry.stop(running.id());
            boolean hasGlobalEventExecutor = Thread.getAllStackTraces().keySet().stream()
                    .anyMatch(thread -> thread.getName().startsWith("globalEventExecutor"));
            assertFalse(hasGlobalEventExecutor);
        } finally {
            registry.stopAll();
        }
    }

    private static String sendKeepAliveGet(Socket socket, String path) throws IOException {
        String request = "GET " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: keep-alive\r\n\r\n";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        return readHttpResponseBody(socket.getInputStream());
    }

    private static String readHttpResponseBody(InputStream in) throws IOException {
        StringBuilder headerBuilder = new StringBuilder();
        int prev = -1;
        int cur;
        while ((cur = in.read()) != -1) {
            headerBuilder.append((char) cur);
            if (prev == '\r' && cur == '\n' && headerBuilder.toString().endsWith("\r\n\r\n")) {
                break;
            }
            prev = cur;
        }
        int contentLength = 0;
        for (String line : headerBuilder.toString().split("\r\n")) {
            if (line.toLowerCase().startsWith("content-length:")) {
                contentLength = Integer.parseInt(line.substring("content-length:".length()).trim());
            }
        }
        byte[] body = in.readNBytes(contentLength);
        return new String(body, StandardCharsets.UTF_8);
    }

    private static OptionalInt awaitTimeWaitSocket(int port) throws IOException {
        long deadlineNanos = System.nanoTime() + TIME_WAIT_BOUND_NANOS;
        OptionalInt timeWaitSockets = TestPorts.timeWaitSocketsInvolving(port);
        while (timeWaitSockets.isPresent() && timeWaitSockets.getAsInt() == 0 && System.nanoTime() < deadlineNanos) {
            LockSupport.parkNanos(10_000_000L);
            timeWaitSockets = TestPorts.timeWaitSocketsInvolving(port);
        }
        return timeWaitSockets;
    }

    private static MockServerSpec spec(String feature, int port) {
        return new MockServerSpec(feature, port, false, null, null, null, true, true, Map.of(), StopMode.FAST, false);
    }

    private static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
