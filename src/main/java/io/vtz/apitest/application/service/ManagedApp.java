package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.ApiProcessPort;
import io.vtz.apitest.application.port.AppEventsPort;
import io.vtz.apitest.application.port.HealthProbePort;
import io.vtz.apitest.domain.app.AppCrash;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.app.HealthCheck;
import io.vtz.apitest.domain.process.ApiProcessSpec;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class ManagedApp {
    static final long INITIAL_BACKOFF_NANOS = TimeUnit.MILLISECONDS.toNanos(25);

    private final AppSpec spec;
    private final ApiProcessPort process;
    private final LogTail tail = new LogTail();
    private volatile boolean ready;

    ManagedApp(AppSpec spec, ApiProcessPort process) {
        this.spec = spec;
        this.process = process;
    }

    AppSpec spec() {
        return spec;
    }

    void start(AppEnvironment environment, AppEventsPort events) {
        events.starting(spec);
        try {
            Map<String, String> resolved = environment.resolve(spec);
            process.start(
                    new ApiProcessSpec(spec.command(), spec.workingDir(), spec.health().url(),
                            spec.health().timeout(), spec.health().interval(), resolved),
                    event -> {
                        if (!ready) {
                            tail.add(event.raw());
                        }
                        events.stdout(spec.name(), event);
                    },
                    line -> {
                        if (!ready) {
                            tail.add(line);
                        }
                        events.stderr(spec.name(), line);
                    });
        } catch (RuntimeException e) {
            throw new AppStartException(spec.name(), "failed to start: " + e.getMessage(), e);
        }
    }

    boolean awaitHealthy(HealthProbePort probe, BooleanSupplier aborted) {
        HealthCheck health = spec.health();
        long deadline = System.nanoTime() + health.timeout().toNanos();
        long maxIntervalNanos = health.interval().toNanos();
        long pauseNanos = Math.min(INITIAL_BACKOFF_NANOS, maxIntervalNanos);
        while (!aborted.getAsBoolean()) {
            failIfExited();
            if (probe.isHealthy(health)) {
                failIfExited();
                ready = true;
                tail.clear();
                return true;
            }
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                throw new AppStartException(spec.name(), "failed to become ready: " + health.url());
            }
            if (!pause(Math.min(remainingNanos, pauseNanos))) {
                return false;
            }
            pauseNanos = nextPauseNanos(pauseNanos, maxIntervalNanos);
        }
        return false;
    }

    static long nextPauseNanos(long currentPauseNanos, long maxIntervalNanos) {
        return currentPauseNanos >= maxIntervalNanos / 2 ? maxIntervalNanos : currentPauseNanos * 2;
    }

    int stop(Duration grace) {
        return process.stop(grace);
    }

    Optional<AppCrash> crash() {
        OptionalInt code = process.exitCode();
        return code.isPresent() ? Optional.of(new AppCrash(spec.name(), code.getAsInt())) : Optional.empty();
    }

    private void failIfExited() {
        OptionalInt code = process.exitCode();
        if (code.isEmpty()) {
            return;
        }
        process.stop(spec.stopGrace());
        List<String> lines = tail.lines();
        String output = lines.isEmpty() ? "no output" : "last output:\n  " + String.join("\n  ", lines);
        throw new AppStartException(spec.name(),
                "exited with code " + code.getAsInt() + " before it became ready, " + output);
    }

    private static boolean pause(long nanos) {
        try {
            Thread.sleep(Duration.ofNanos(nanos));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
