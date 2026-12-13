package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.process.ApiProcessSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ApiProcessSupervisorTest {
    private static final Duration EXIT_BOUND = Duration.ofSeconds(30);

    @Test
    void slowStdoutSinkDoesNotBlockApiOutputDrain() throws InterruptedException {
        ApiProcessSupervisor supervisor = new ApiProcessSupervisor();
        try (BlockingConsumer<LogEvent> blockedSink = new BlockingConsumer<>()) {
            ApiProcessSpec spec = spec(List.of("sh", "-c", "yes line | head -n 200000"), Duration.ofSeconds(5));

            supervisor.start(spec, blockedSink, line -> {
            });

            waitUntilNotRunning(supervisor, EXIT_BOUND);

            assertFalse(supervisor.isRunning(), "the process cannot exit while its stdout is not drained");
            assertEquals(0, supervisor.stop());
        } finally {
            supervisor.stop();
        }
    }

    @Test
    void awaitReadyDoesNotWaitForTheHealthTimeoutWhenProcessExits() {
        ApiProcessSupervisor supervisor = new ApiProcessSupervisor();
        try {
            ApiProcessSpec spec = spec(List.of("sh", "-c", "exit 7"), Duration.ofMinutes(10));
            supervisor.start(spec, event -> {
            }, line -> {
            });

            assertFalse(supervisor.awaitReady(spec));
            assertFalse(supervisor.isRunning());
        } finally {
            supervisor.stop();
        }
    }

    @Test
    void awaitReadyReturnsPromptlyWhenInterrupted() {
        ApiProcessSupervisor supervisor = new ApiProcessSupervisor();
        ApiProcessSpec spec = spec(List.of("sh", "-c", "sleep 1"), Duration.ofSeconds(10));

        Thread.currentThread().interrupt();
        try {
            assertFalse(supervisor.awaitReady(spec));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void nullLogConsumersStillDrainProcessOutputUntilExit() throws InterruptedException {
        ApiProcessSupervisor supervisor = new ApiProcessSupervisor();
        try {
            ApiProcessSpec spec = spec(List.of("sh", "-c", "yes line | head -n 50000"), Duration.ofSeconds(5));

            supervisor.start(spec, null, null);
            waitUntilNotRunning(supervisor, EXIT_BOUND);

            assertFalse(supervisor.isRunning());
            assertEquals(0, supervisor.stop());
        } finally {
            supervisor.stop();
        }
    }

    @Test
    void silentSubprocessesDoNotStarveVirtualThreadCarriersOrStop() throws Exception {
        int count = Math.max(2, Runtime.getRuntime().availableProcessors() / 2 + 1);
        List<ApiProcessSupervisor> supervisors = new ArrayList<>(count);
        try {
            ApiProcessSpec silent = spec(List.of("sleep", "60"), Duration.ofSeconds(5));
            for (int i = 0; i < count; i++) {
                ApiProcessSupervisor supervisor = new ApiProcessSupervisor();
                supervisors.add(supervisor);
                supervisor.start(silent, event -> {
                }, line -> {
                });
            }
            Thread.sleep(100);

            long start = System.nanoTime();
            List<Thread> readerThreads = Thread.getAllStackTraces().keySet().stream()
                    .filter(thread -> "ato-api-stdout-reader".equals(thread.getName())
                            || "ato-api-stderr-reader".equals(thread.getName()))
                    .toList();
            assertEquals(count * 2, readerThreads.size(),
                    "pipe readers must be platform threads, not virtual threads");
            assertTrue(readerThreads.stream().allMatch(thread -> !thread.isVirtual() && thread.isDaemon()));

            CountDownLatch virtualTasksDone = new CountDownLatch(count);
            for (int i = 0; i < count; i++) {
                Thread.ofVirtual().start(virtualTasksDone::countDown);
            }
            assertTrue(virtualTasksDone.await(1, TimeUnit.SECONDS),
                    "virtual thread tasks starved while silent subprocesses were running");

            CountDownLatch stopsDone = new CountDownLatch(count);
            for (ApiProcessSupervisor supervisor : supervisors) {
                Thread.ofVirtual().start(() -> {
                    supervisor.stop(Duration.ofSeconds(1));
                    stopsDone.countDown();
                });
            }
            assertTrue(stopsDone.await(1, TimeUnit.SECONDS),
                    "ApiProcessSupervisor.stop() on virtual threads did not complete promptly");
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(elapsedMillis < 1_000, "elapsed=" + elapsedMillis + "ms");
        } finally {
            for (ApiProcessSupervisor supervisor : supervisors) {
                supervisor.stop(Duration.ofSeconds(1));
            }
        }
    }

    private static ApiProcessSpec spec(List<String> command, Duration timeout) {
        return new ApiProcessSpec(
                command,
                null,
                URI.create("http://127.0.0.1:1"),
                timeout,
                Duration.ofMillis(25),
                Map.of());
    }

    private static void waitUntilNotRunning(ApiProcessSupervisor supervisor, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!supervisor.isRunning()) {
                return;
            }
            Thread.sleep(25);
        }
    }
}
