package io.vtz.apitest.infrastructure.karate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class MockPortReservations implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(MockPortReservations.class);
    private static final boolean ON_LINUX = System.getProperty("os.name", "").startsWith("Linux");

    private final Map<Integer, Socket> placeholders = new ConcurrentHashMap<>();

    boolean reserve(int port) {
        return ON_LINUX && port > 0 && placeholders.computeIfAbsent(port, MockPortReservations::bindPlaceholder) != null;
    }

    void reserveAll(Collection<Integer> ports) {
        if (!ON_LINUX || ports == null) {
            return;
        }
        for (Integer port : ports) {
            if (port != null && port > 0) {
                reserve(port);
            }
        }
    }

    @Override
    public void close() {
        for (Integer port : List.copyOf(placeholders.keySet())) {
            Socket socket = placeholders.remove(port);
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException e) {
                    LOG.debug("could not close mock port reservation on {}: {}", port, e.toString());
                }
            }
        }
    }

    private static Socket bindPlaceholder(int port) {
        Socket placeholder = new Socket();
        try {
            placeholder.setReuseAddress(true);
            placeholder.bind(new InetSocketAddress(port));
            return placeholder;
        } catch (IOException | RuntimeException e) {
            try {
                placeholder.close();
            } catch (IOException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            LOG.warn("mock server port {} could not be reserved; outbound connections may take it: {}", port, e.toString());
            return null;
        }
    }
}
