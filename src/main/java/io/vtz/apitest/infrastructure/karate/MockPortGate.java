package io.vtz.apitest.infrastructure.karate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

final class MockPortGate {
    private static final Logger LOG = LoggerFactory.getLogger(MockPortGate.class);

    private static final long DEFAULT_WAIT_CAP_MILLIS = 70_000;
    private static final long FAST_POLL_MILLIS = 10;
    private static final long FAST_POLL_WINDOW_MILLIS = 2_000;
    private static final long SLOW_POLL_MILLIS = 500;

    private final Map<Integer, Integer> closingPorts = new ConcurrentHashMap<>();
    private final long waitCapMillis;

    MockPortGate() {
        this(DEFAULT_WAIT_CAP_MILLIS);
    }

    MockPortGate(long waitCapMillis) {
        this.waitCapMillis = waitCapMillis;
    }

    void markClosing(int port) {
        closingPorts.merge(port, 1, Integer::sum);
    }

    void unmarkClosing(int port) {
        closingPorts.computeIfPresent(port, (key, count) -> count == 1 ? null : count - 1);
    }

    boolean isClosing(int port) {
        return closingPorts.containsKey(port);
    }

    void awaitListenerGone(int port) {
        awaitUntil(port, () -> MockPortProbe.isPortFree(port) && MockPortProbe.isConnectRefused(port), () -> false);
    }

    void awaitBindable(int port, BooleanSupplier aborted) {
        awaitUntil(port, () -> !isClosing(port) && MockPortProbe.isPortFree(port), aborted);
    }

    private void awaitUntil(int port, BooleanSupplier ready, BooleanSupplier aborted) {
        long startNanos = System.nanoTime();
        long deadlineNanos = startNanos + waitCapMillis * 1_000_000L;
        boolean warned = false;
        while (!ready.getAsBoolean()) {
            if (aborted.getAsBoolean()) {
                throw new IllegalStateException("mock server start on port " + port + " aborted by a concurrent stopAll");
            }
            if (!isClosing(port) && MockPortProbe.hasActiveListener(port)) {
                throw new IllegalStateException("mock server port " + port
                        + " is held by an active listener (permanent conflict, not a transient TIME_WAIT)");
            }
            long nowNanos = System.nanoTime();
            long remainingMillis = (deadlineNanos - nowNanos) / 1_000_000L;
            if (nowNanos >= deadlineNanos) {
                throw new IllegalStateException("mock server port " + port + " still in use after " + waitCapMillis + "ms");
            }
            long elapsedMillis = (nowNanos - startNanos) / 1_000_000L;
            if (!warned && elapsedMillis >= FAST_POLL_WINDOW_MILLIS) {
                LOG.warn("mock server port {} not released yet; waiting (remaining {}ms)", port, remainingMillis);
                warned = true;
            }
            long pollMillis = elapsedMillis < FAST_POLL_WINDOW_MILLIS ? FAST_POLL_MILLIS : SLOW_POLL_MILLIS;
            sleep(Math.min(pollMillis, Math.max(1, remainingMillis)));
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for mock server port to free", e);
        }
    }
}
