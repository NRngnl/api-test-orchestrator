package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.ApiProcessPort;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.app.HealthCheck;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.process.ApiProcessSpec;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private static AppSpec spec(Duration timeout, Duration interval) {
        URI uri = URI.create("http://127.0.0.1:8080");
        return new AppSpec("api", List.of("cmd"), null, null, Map.of(), Map.of(), Map.of(), uri,
                new HealthCheck(HealthCheck.Kind.TCP, uri, timeout, interval), Duration.ofSeconds(1), List.of());
    }

    private static final class AliveProcess implements ApiProcessPort {
        @Override
        public void start(ApiProcessSpec spec, Consumer<LogEvent> stdout, Consumer<String> stderr) {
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
            return true;
        }

        @Override
        public OptionalInt exitCode() {
            return OptionalInt.empty();
        }

        @Override
        public void close() {
        }
    }
}
