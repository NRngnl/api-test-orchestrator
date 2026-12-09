package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.BindException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FixedPortRestartStressTest {
    private static final int CYCLES = 200;
    private static final int KEEP_ALIVE_CONNECTIONS = 3;
    private static final int THREAD_SLACK = 3;
    private static final long THREAD_SETTLE_MILLIS = 40_000;
    private static final long RESPONSE_BOUND_SECONDS = 30;
    private static final Duration CLIENT_SHUTDOWN = Duration.ofSeconds(30);
    private static final String FEATURE = Path.of("src/test/resources/mock/stress-mock.feature").toAbsolutePath().toString();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @Timeout(value = 15, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void twoHundredStopStartCyclesOnOneFixedPortNeverFailToBindAndLeaveNoThreadsBehind(boolean keepAlive) throws Exception {
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            assertRestartsStayBindableAndThreadsReturnToBaseline(registry, port, keepAlive);
        } finally {
            registry.stopAll();
        }
    }

    private static void assertRestartsStayBindableAndThreadsReturnToBaseline(
            KarateMockServerRegistry registry, int port, boolean keepAlive) throws Exception {
        List<String> failures = new ArrayList<>();
        runCycle(registry, port, keepAlive, failures);
        int baselineThreads = settledThreadCount();
        int peakThreads = baselineThreads;
        int maxTimeWaitSockets = -1;
        long startNanos = System.nanoTime();

        for (int cycle = 1; cycle <= CYCLES; cycle++) {
            maxTimeWaitSockets = Math.max(maxTimeWaitSockets, runCycle(registry, port, keepAlive, failures));
            peakThreads = Math.max(peakThreads, threadCount());
        }
        long durationMillis = (System.nanoTime() - startNanos) / 1_000_000L;

        int finalThreads = awaitThreadCountAtMost(baselineThreads + THREAD_SLACK);
        System.out.printf("STRESS keepAlive=%b cycles=%d bindFailures=%d otherFailures=%d durationMs=%d maxTimeWaitSockets=%d"
                        + " threadsBaseline=%d threadsPeak=%d threadsFinal=%d%n",
                keepAlive, CYCLES, count(failures, "BindException"), count(failures, "other"), durationMillis,
                maxTimeWaitSockets, baselineThreads, peakThreads, finalThreads);

        assertEquals(0, count(failures, "BindException"), failures.toString());
        assertTrue(failures.isEmpty(), failures.toString());
        if (maxTimeWaitSockets >= 0) {
            assertTrue(maxTimeWaitSockets > 0, "the cycles never left a TIME_WAIT socket on the mock port");
        }
        assertTrue(finalThreads <= baselineThreads + THREAD_SLACK,
                "threads did not return to baseline " + baselineThreads + ": " + finalThreads
                        + " live " + threadNameHistogram());
    }

    private static int runCycle(KarateMockServerRegistry registry, int port, boolean keepAlive, List<String> failures)
            throws Exception {
        RunningMockServer running;
        CountDownLatch slowArrived = new CountDownLatch(1);
        try {
            running = registry.start(new MockServerSpec(
                    FEATURE, port, false, null, null, null, true, true, Map.of("slowArrived", slowArrived), StopMode.FAST, keepAlive));
        } catch (RuntimeException e) {
            failures.add((causedByBind(e) ? "BindException: " : "other: ") + e);
            return 0;
        }
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).build();
        try {
            List<CompletableFuture<HttpResponse<String>>> parallelRequests = IntStream.range(0, KEEP_ALIVE_CONNECTIONS)
                    .mapToObj(i -> client.sendAsync(get(port, "/health"), HttpResponse.BodyHandlers.ofString()))
                    .toList();
            for (CompletableFuture<HttpResponse<String>> response : parallelRequests) {
                assertEquals(200, response.get(RESPONSE_BOUND_SECONDS, TimeUnit.SECONDS).statusCode());
            }
            CompletableFuture<HttpResponse<String>> inFlight =
                    client.sendAsync(get(port, "/slow"), HttpResponse.BodyHandlers.ofString());
            assertTrue(slowArrived.await(RESPONSE_BOUND_SECONDS, TimeUnit.SECONDS), "the mock never received the delayed request");
            assertFalse(inFlight.isDone(), "the delayed request finished before stop(), so nothing was in flight");

            registry.stop(running.id());

            int timeWaitSockets = timeWaitSockets(port);
            inFlight.handle((response, error) -> null).get(RESPONSE_BOUND_SECONDS, TimeUnit.SECONDS);
            return timeWaitSockets;
        } finally {
            client.shutdownNow();
            if (!client.awaitTermination(CLIENT_SHUTDOWN)) {
                failures.add("other: HTTP client did not terminate within " + CLIENT_SHUTDOWN);
            }
        }
    }

    private static HttpRequest get(int port, String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
    }

    private static boolean causedByBind(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof BindException) {
                return true;
            }
        }
        return false;
    }

    private static long count(List<String> failures, String kind) {
        return failures.stream().filter(failure -> failure.startsWith(kind)).count();
    }

    private static int threadCount() {
        return ManagementFactory.getThreadMXBean().getThreadCount();
    }

    private static int settledThreadCount() throws InterruptedException {
        long deadlineNanos = System.nanoTime() + THREAD_SETTLE_MILLIS * 1_000_000L;
        int last = threadCount();
        long stableSinceNanos = System.nanoTime();
        while (System.nanoTime() < deadlineNanos && System.nanoTime() - stableSinceNanos < 3_000_000_000L) {
            Thread.sleep(100);
            int current = threadCount();
            if (current != last) {
                last = current;
                stableSinceNanos = System.nanoTime();
            }
        }
        return last;
    }

    private static int awaitThreadCountAtMost(int limit) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + THREAD_SETTLE_MILLIS * 1_000_000L;
        int current = threadCount();
        while (current > limit && System.nanoTime() < deadlineNanos) {
            Thread.sleep(250);
            current = threadCount();
        }
        return current;
    }

    private static Map<String, Integer> threadNameHistogram() {
        Map<String, Integer> histogram = new TreeMap<>();
        Thread.getAllStackTraces().keySet().forEach(thread ->
                histogram.merge(thread.getName().replaceAll("[0-9]+", "#"), 1, Integer::sum));
        return histogram;
    }

    private static int timeWaitSockets(int port) throws IOException {
        int count = 0;
        String suffix = String.format(":%04X", port);
        for (String table : List.of("/proc/net/tcp", "/proc/net/tcp6")) {
            Path path = Path.of(table);
            if (!Files.isReadable(path)) {
                return -1;
            }
            for (String line : Files.readAllLines(path).stream().skip(1).toList()) {
                String[] columns = line.trim().split("\\s+");
                if (columns[3].equals("06") && columns[1].endsWith(suffix)) {
                    count++;
                }
            }
        }
        return count;
    }

    private static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
