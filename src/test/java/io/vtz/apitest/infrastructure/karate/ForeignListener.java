package io.vtz.apitest.infrastructure.karate;

import java.io.IOException;
import java.net.ServerSocket;

final class ForeignListener implements AutoCloseable {
    private final Thread binder;
    private volatile ServerSocket socket;
    private volatile boolean closed;

    private ForeignListener(int port) {
        binder = new Thread(() -> bindWhenFree(port), "foreign-listener-" + port);
        binder.setDaemon(true);
    }

    static ForeignListener bindingOnceFree(int port) {
        ForeignListener listener = new ForeignListener(port);
        listener.binder.start();
        return listener;
    }

    private void bindWhenFree(int port) {
        while (!closed) {
            try {
                socket = new ServerSocket(port);
                return;
            } catch (IOException busy) {
                Thread.onSpinWait();
            }
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        try {
            binder.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        ServerSocket bound = socket;
        if (bound != null) {
            bound.close();
        }
    }
}
