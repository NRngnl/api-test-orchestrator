package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 5, unit = TimeUnit.MINUTES)
class KarateMockServerRegistryStopTest {
    private static final String FEATURE = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
    private static final long SHORT_WAIT_CAP_MILLIS = 300;
    private static final long FAST_STOP_LIMIT_MILLIS = 1_000;
    private static final int FAST_STOP_SAMPLES = 5;
    private static final int STOP_ALL_RACE_ROUNDS = 40;
    private static final int DYNAMIC_MOCKS_STOPPED_FIRST = 5;

    @ParameterizedTest
    @EnumSource(StopMode.class)
    void stopReturnsOnlyAfterTheListenerIsGone(StopMode mode) throws IOException {
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        RunningMockServer running = registry.start(spec(port, mode));

        registry.stop(running.id());

        assertTrue(MockPortProbe.isConnectRefused(port), "listener still accepts connections after stop()");
        assertTrue(MockPortProbe.isPortFree(port), "port still not bindable after stop()");
        assertTrue(registry.runningServers().isEmpty());
    }

    @ParameterizedTest
    @EnumSource(StopMode.class)
    void stopAllReturnsOnlyAfterEveryListenerIsGone(StopMode mode) throws IOException {
        int fixedPort = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        registry.start(spec(fixedPort, mode));
        RunningMockServer dynamic = registry.start(MockServerSpec.dynamicPort(FEATURE, mode, false));

        registry.stopAll();

        for (int port : new int[] {fixedPort, dynamic.port()}) {
            assertTrue(MockPortProbe.isConnectRefused(port), "listener still accepts connections on " + port);
            assertTrue(MockPortProbe.isPortFree(port), "port " + port + " not bindable after stopAll()");
        }
        assertTrue(registry.runningServers().isEmpty());
    }

    @Test
    void dynamicPortMockFreesItsBoundPortOnStop() {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        RunningMockServer running = registry.start(MockServerSpec.dynamicPort(FEATURE, StopMode.FAST, false));

        registry.stop(running.id());

        assertTrue(MockPortProbe.isConnectRefused(running.port()));
        assertTrue(MockPortProbe.isPortFree(running.port()));
    }

    @Test
    void fastStopReturnsWithinOneSecond() throws IOException {
        long[] stopMillis = new long[FAST_STOP_SAMPLES];
        for (int sample = 0; sample < stopMillis.length; sample++) {
            stopMillis[sample] = timedStop(StopMode.FAST);
        }
        Arrays.sort(stopMillis);

        assertTrue(stopMillis[stopMillis.length / 2] < FAST_STOP_LIMIT_MILLIS,
                "median fast stop is too slow, sorted stop times in ms: " + Arrays.toString(stopMillis));
    }

    @Test
    void restartOnSamePortRightAfterFastStopBindsWithoutFailing() throws IOException {
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            for (int cycle = 0; cycle < 5; cycle++) {
                RunningMockServer running = registry.start(spec(port, StopMode.FAST));
                registry.stop(running.id());
            }
            assertEquals(port, registry.start(spec(port, StopMode.FAST)).port());
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void startOnAFixedPortWhileStopAllIsStoppingBindsAfterTheStopAndServes() throws Exception {
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (int round = 0; round < STOP_ALL_RACE_ROUNDS; round++) {
                for (int dynamic = 0; dynamic < DYNAMIC_MOCKS_STOPPED_FIRST; dynamic++) {
                    registry.start(MockServerSpec.dynamicPort(FEATURE, StopMode.FAST, false));
                }
                registry.start(spec(port, StopMode.FAST));
                Future<?> stopAll = pool.submit(registry::stopAll);
                awaitRegistryEmpty(registry);

                RunningMockServer replacement = registry.start(spec(port, StopMode.FAST));

                stopAll.get(30, TimeUnit.SECONDS);
                assertEquals(port, replacement.port());
                assertEquals(List.of(replacement.id()), registry.runningServers().stream().map(RunningMockServer::id).toList());
                assertEquals(200, client.send(get(port), HttpResponse.BodyHandlers.ofString()).statusCode());
                registry.stop(replacement.id());
            }
        } finally {
            pool.shutdownNow();
            registry.stopAll();
        }
    }

    @Test
    void stopThatCannotConfirmTheListenerGoneDropsTheMockAndLaterStopAllDoesNotRetryIt() throws Exception {
        int port = availablePort();
        try (ForeignListenerGate gate = new ForeignListenerGate(port, SHORT_WAIT_CAP_MILLIS)) {
            KarateMockServerRegistry registry = new KarateMockServerRegistry(gate);
            RunningMockServer running = registry.start(spec(port, StopMode.FAST));

            assertThrows(IllegalStateException.class, () -> registry.stop(running.id()));

            assertTrue(registry.runningServers().isEmpty());
            assertDoesNotThrow(registry::stopAll);
        }
    }

    @Test
    void stopAllThatCannotConfirmOneListenerGoneStopsTheOthersAndDropsEveryMock() throws Exception {
        int port = availablePort();
        try (ForeignListenerGate gate = new ForeignListenerGate(port, SHORT_WAIT_CAP_MILLIS)) {
            KarateMockServerRegistry registry = new KarateMockServerRegistry(gate);
            registry.start(spec(port, StopMode.FAST));
            RunningMockServer dynamic = registry.start(MockServerSpec.dynamicPort(FEATURE, StopMode.FAST, false));

            assertThrows(IllegalStateException.class, registry::stopAll);

            assertTrue(registry.runningServers().isEmpty());
            assertTrue(MockPortProbe.isConnectRefused(dynamic.port()));
            assertDoesNotThrow(registry::stopAll);
        }
    }

    @Test
    void supersedeThatCannotConfirmTheOldListenerGoneFailsTheStartAndDropsTheOldMock() throws Exception {
        int port = availablePort();
        try (ForeignListenerGate gate = new ForeignListenerGate(port, SHORT_WAIT_CAP_MILLIS)) {
            KarateMockServerRegistry registry = new KarateMockServerRegistry(gate);
            registry.start(spec(port, StopMode.FAST));

            assertThrows(IllegalStateException.class, () -> registry.start(
                    new MockServerSpec(FEATURE, port, false, null, null, null, true, true, Map.of(), StopMode.FAST, true)));

            assertTrue(registry.runningServers().isEmpty());
            assertDoesNotThrow(registry::stopAll);
        }
    }

    private static void awaitRegistryEmpty(KarateMockServerRegistry registry) {
        long deadlineNanos = System.nanoTime() + 30_000_000_000L;
        while (!registry.runningServers().isEmpty()) {
            assertTrue(System.nanoTime() < deadlineNanos, "stopAll never took the registered mocks");
            Thread.onSpinWait();
        }
    }

    private static HttpRequest get(int port) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health")).GET().build();
    }

    private static long timedStop(StopMode mode) throws IOException {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        RunningMockServer running = registry.start(spec(availablePort(), mode));
        long startNanos = System.nanoTime();
        registry.stop(running.id());
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static MockServerSpec spec(int port, StopMode mode) {
        return new MockServerSpec(FEATURE, port, false, null, null, null, true, true, Map.of(), mode, false);
    }

    private static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
