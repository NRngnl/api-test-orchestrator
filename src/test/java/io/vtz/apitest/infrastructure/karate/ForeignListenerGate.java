package io.vtz.apitest.infrastructure.karate;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;

final class ForeignListenerGate extends MockPortGate implements AutoCloseable {
    private static final Duration BIND_BOUND = Duration.ofSeconds(30);

    private final int port;
    private ServerSocket foreign;

    ForeignListenerGate(int port, long waitCapMillis) {
        super(waitCapMillis);
        this.port = port;
    }

    @Override
    void awaitListenerGone(int stoppedPort) {
        if (stoppedPort == port) {
            bindForeignListener();
        }
        super.awaitListenerGone(stoppedPort);
    }

    private void bindForeignListener() {
        long deadlineNanos = System.nanoTime() + BIND_BOUND.toNanos();
        while (foreign == null) {
            try {
                foreign = new ServerSocket(port);
            } catch (IOException heldByTheStoppingMock) {
                if (System.nanoTime() >= deadlineNanos) {
                    throw new AssertionError("the stopping mock never released port " + port, heldByTheStoppingMock);
                }
                LockSupport.parkNanos(1_000_000L);
            }
        }
    }

    @Override
    public void close() throws IOException {
        if (foreign != null) {
            foreign.close();
        }
    }
}
