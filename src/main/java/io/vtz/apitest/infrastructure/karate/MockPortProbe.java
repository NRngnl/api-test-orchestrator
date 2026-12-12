package io.vtz.apitest.infrastructure.karate;

import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

final class MockPortProbe {
    private static final int CONNECT_TIMEOUT_MILLIS = 200;

    private MockPortProbe() {
    }

    static boolean isPortFree(int port) {
        try (ServerSocketChannel probe = ServerSocketChannel.open()) {
            probe.bind(new InetSocketAddress(port));
            return true;
        } catch (BindException e) {
            return false;
        } catch (IOException e) {
            throw new IllegalStateException("failed probing mock server port " + port, e);
        }
    }

    static boolean hasActiveListener(int port) {
        return hasActiveListenerOn("127.0.0.1", port) || hasActiveListenerOn("::1", port);
    }

    static boolean isConnectRefused(int port) {
        return isConnectRefusedOn("127.0.0.1", port) && !hasActiveListenerOn("::1", port);
    }

    static boolean connectsToListener(SocketChannel probe, int port) throws IOException {
        return connectsToListener(probe, "127.0.0.1", port);
    }

    private static boolean hasActiveListenerOn(String host, int port) {
        try (SocketChannel probe = SocketChannel.open()) {
            return connectsToListener(probe, host, port);
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean isConnectRefusedOn(String host, int port) {
        try (SocketChannel probe = SocketChannel.open()) {
            return !connectsToListener(probe, host, port);
        } catch (ConnectException e) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean connectsToListener(SocketChannel probe, String host, int port) throws IOException {
        probe.socket().setSoLinger(true, 0);
        probe.socket().connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MILLIS);
        return probe.socket().getLocalPort() != port;
    }
}
