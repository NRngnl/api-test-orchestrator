package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.process.ApiProcessSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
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
