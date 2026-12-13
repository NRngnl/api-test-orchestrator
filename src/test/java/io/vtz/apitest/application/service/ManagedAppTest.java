package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.ApiProcessPort;
import io.vtz.apitest.application.port.AppEventsPort;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.app.HealthCheck;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.process.ApiProcessSpec;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagedAppTest {
    @Test
    void progressiveBackoffDoublesUpToConfiguredInterval() {
        long interval = TimeUnit.MILLISECONDS.toNanos(1000);
        long pause = Math.min(ManagedApp.INITIAL_BACKOFF_NANOS, interval);

        assertEquals(TimeUnit.MILLISECONDS.toNanos(25), pause);
        pause = ManagedApp.nextPauseNanos(pause, interval);
        assertEquals(TimeUnit.MILLISECONDS.toNanos(50), pause);
        pause = ManagedApp.nextPauseNanos(pause, interval);
        assertEquals(TimeUnit.MILLISECONDS.toNanos(100), pause);
        pause = ManagedApp.nextPauseNanos(pause, interval);
        assertEquals(TimeUnit.MILLISECONDS.toNanos(200), pause);
        pause = ManagedApp.nextPauseNanos(pause, interval);
        assertEquals(TimeUnit.MILLISECONDS.toNanos(400), pause);
        pause = ManagedApp.nextPauseNanos(pause, interval);
        assertEquals(TimeUnit.MILLISECONDS.toNanos(800), pause);
        pause = ManagedApp.nextPauseNanos(pause, interval);
        assertEquals(TimeUnit.MILLISECONDS.toNanos(1000), pause);
        pause = ManagedApp.nextPauseNanos(pause, interval);
        assertEquals(TimeUnit.MILLISECONDS.toNanos(1000), pause);
    }

    @Test
    void awaitHealthyDetectsFastReadinessWithoutSleepingFullInterval() {
        ManagedApp app = new ManagedApp(spec(Duration.ofSeconds(5), Duration.ofMillis(1000)), new AliveProcess());
        AtomicInteger attempts = new AtomicInteger();

        long start = System.nanoTime();
        boolean healthy = app.awaitHealthy(check -> attempts.incrementAndGet() >= 2, () -> false);
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue(healthy);
        assertEquals(2, attempts.get());
        assertTrue(elapsedMillis < 500, "elapsed=" + elapsedMillis + "ms");
    }

    @Test
    void awaitHealthyNeverSleepsPastDeadline() {
        ManagedApp app = new ManagedApp(spec(Duration.ofMillis(60), Duration.ofMillis(2000)), new AliveProcess());

        long start = System.nanoTime();
        assertThrows(AppStartException.class, () -> app.awaitHealthy(check -> false, () -> false));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue(elapsedMillis < 500, "elapsed=" + elapsedMillis + "ms");
    }

    @Test
    void logTailClearRemovesBufferedLines() {
        LogTail tail = new LogTail();
        tail.add("line-1");
        tail.add("line-2");
        assertEquals(List.of("line-1", "line-2"), tail.lines());

        tail.clear();

        assertEquals(List.of(), tail.lines());
        tail.add("line-3");
        assertEquals(List.of("line-3"), tail.lines());
    }

    @Test
    void startupCrashIncludesCapturedStdoutAndStderrInError() {
        AliveProcess process = new AliveProcess();
        RecordingEvents events = new RecordingEvents();
        ManagedApp app = new ManagedApp(spec(Duration.ofSeconds(5), Duration.ofMillis(50)), process);

        app.start(environment(), events);
        process.emitStdout("boot-out");
        process.emitStderr("boot-err");
        process.exitWith(7);

        AppStartException error = assertThrows(AppStartException.class, () -> app.awaitHealthy(check -> false, () -> false));

        assertTrue(error.getMessage().contains("boot-out"));
        assertTrue(error.getMessage().contains("boot-err"));
    }

    @Test
    void awaitHealthyClearsStartupTailAndSkipsTailCaptureAfterReady() {
        AliveProcess process = new AliveProcess();
        RecordingEvents events = new RecordingEvents();
        ManagedApp app = new ManagedApp(spec(Duration.ofSeconds(5), Duration.ofMillis(50)), process);

        app.start(environment(), events);
        process.emitStdout("boot-out");
        process.emitStderr("boot-err");
        assertTrue(app.awaitHealthy(check -> true, () -> false));

        process.emitStdout("post-ready-out");
        process.emitStderr("post-ready-err");

        assertEquals(List.of("boot-out", "post-ready-out"), events.stdout);
        assertEquals(List.of("boot-err", "post-ready-err"), events.stderr);

        process.exitWith(9);
        AppStartException error = assertThrows(AppStartException.class, () -> app.awaitHealthy(check -> true, () -> false));
        assertTrue(error.getMessage().contains("no output"), error.getMessage());
        assertFalse(error.getMessage().contains("boot-out"));
        assertFalse(error.getMessage().contains("post-ready-out"));
        assertFalse(error.getMessage().contains("post-ready-err"));
    }

    private static AppEnvironment environment() {
        return new AppEnvironment(new DotenvParser(), Map.of(), UnaryOperator.identity(), true);
    }

    private static AppSpec spec(Duration timeout, Duration interval) {
        URI uri = URI.create("http://127.0.0.1:8080");
        return new AppSpec("api", List.of("cmd"), null, null, Map.of(), Map.of(), Map.of(), uri,
                new HealthCheck(HealthCheck.Kind.TCP, uri, timeout, interval), Duration.ofSeconds(1), List.of());
    }

    private static final class RecordingEvents implements AppEventsPort {
        private final List<String> stdout = new ArrayList<>();
        private final List<String> stderr = new ArrayList<>();

        @Override
        public void starting(AppSpec app) {
        }

        @Override
        public void ready(AppSpec app) {
        }

        @Override
        public void stdout(String app, LogEvent event) {
            stdout.add(event.raw());
        }

        @Override
        public void stderr(String app, String line) {
            stderr.add(line);
        }
    }

    private static final class AliveProcess implements ApiProcessPort {
        private Consumer<LogEvent> stdout;
        private Consumer<String> stderr;
        private Integer exitCode;

        @Override
        public void start(ApiProcessSpec spec, Consumer<LogEvent> stdout, Consumer<String> stderr) {
            this.stdout = stdout;
            this.stderr = stderr;
        }

        void emitStdout(String line) {
            stdout.accept(new LogEvent(Instant.now(), null, line, line, false, null, null, null, null, null, null, null));
        }

        void emitStderr(String line) {
            stderr.accept(line);
        }

        void exitWith(int code) {
            exitCode = code;
        }

        @Override
        public boolean awaitReady(ApiProcessSpec spec) {
            return true;
        }

        @Override
        public int stop() {
            return 0;
        }

        @Override
        public int stop(Duration grace) {
            return 0;
        }

        @Override
        public boolean isRunning() {
            return exitCode == null;
        }

        @Override
        public OptionalInt exitCode() {
            return exitCode == null ? OptionalInt.empty() : OptionalInt.of(exitCode);
        }

        @Override
        public void close() {
        }
    }
}
