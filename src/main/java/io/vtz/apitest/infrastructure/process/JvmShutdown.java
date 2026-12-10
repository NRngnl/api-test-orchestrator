package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.application.port.ShutdownPort;

import java.time.Duration;

public final class JvmShutdown implements ShutdownPort {
    private static final Duration DEFAULT_BOUND = Duration.ofSeconds(20);

    private final Duration bound;

    public JvmShutdown() {
        this(DEFAULT_BOUND);
    }

    public JvmShutdown(Duration bound) {
        this.bound = bound;
    }

    @Override
    public Runnable register(Runnable action) {
        Thread hook = new Thread(() -> runBounded(action), "ato-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        return () -> unregister(hook);
    }

    private void runBounded(Runnable action) {
        Thread worker = Thread.ofPlatform().daemon().name("ato-shutdown-worker").start(action);
        try {
            worker.join(bound);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void unregister(Thread hook) {
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException alreadyShuttingDown) {
            return;
        }
    }
}
