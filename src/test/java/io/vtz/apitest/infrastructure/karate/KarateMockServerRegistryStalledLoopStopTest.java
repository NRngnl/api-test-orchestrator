package io.vtz.apitest.infrastructure.karate;

import io.netty.channel.EventLoopGroup;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KarateMockServerRegistryStalledLoopStopTest {
    private static final String FEATURE = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
    private static final int CLOSE_TIMEOUT_MILLIS = 20_000;
    private static final long QUEUED_REGISTRATION_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(20);

    @Test
    @Timeout(value = 90, unit = TimeUnit.SECONDS)
    void connectionAcceptedWhileAWorkerThreadIsNotScheduledDoesNotOutliveTheStop() throws Exception {
        int port = availablePort();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        CountDownLatch resume = new CountDownLatch(1);
        try (Socket client = new Socket()) {
            RunningMockServer running = registry.start(spec(port));
            EventLoopGroup workers = MockWorkerShutdown.workerGroupOf(registry.serverOnPort(port));
            assertNotNull(workers, "the Karate worker group is unavailable");
            stallEveryWorker(workers, resume);

            client.connect(new InetSocketAddress("127.0.0.1", port));
            client.getOutputStream().write("GET /health HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            awaitRegistrationQueued(workers);

            registry.stop(running.id());
            resume.countDown();

            assertFalse(serverLeavesConnectionOpen(client),
                    "the stopped mock left a connection open for " + CLOSE_TIMEOUT_MILLIS + " ms");
        } finally {
            resume.countDown();
            registry.stopAll();
        }
    }

    private static void stallEveryWorker(EventLoopGroup workers, CountDownLatch resume) throws InterruptedException {
        List<EventExecutor> loops = new ArrayList<>();
        workers.forEach(loops::add);
        CountDownLatch stalled = new CountDownLatch(loops.size());
        for (EventExecutor loop : loops) {
            loop.execute(() -> {
                stalled.countDown();
                awaitQuietly(resume);
            });
        }
        assertTrue(stalled.await(20, TimeUnit.SECONDS), "a worker loop did not start");
    }

    private static void awaitRegistrationQueued(EventLoopGroup workers) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + QUEUED_REGISTRATION_TIMEOUT_NANOS;
        while (queuedTasks(workers) == 0) {
            assertTrue(System.nanoTime() < deadlineNanos, "the mock never accepted the connection");
            Thread.sleep(5);
        }
    }

    private static int queuedTasks(EventLoopGroup workers) {
        int queued = 0;
        for (EventExecutor loop : workers) {
            queued += ((SingleThreadEventExecutor) loop).pendingTasks();
        }
        return queued;
    }

    private static boolean serverLeavesConnectionOpen(Socket client) throws IOException {
        client.setSoTimeout(CLOSE_TIMEOUT_MILLIS);
        try {
            client.getInputStream().readAllBytes();
            return false;
        } catch (SocketTimeoutException e) {
            return true;
        } catch (SocketException e) {
            return false;
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static MockServerSpec spec(int port) {
        return new MockServerSpec(FEATURE, port, false, null, null, null, true, true, Map.of(), StopMode.FAST, false);
    }

    private static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
