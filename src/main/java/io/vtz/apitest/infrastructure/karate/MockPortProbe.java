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
        try (SocketChannel probe = SocketChannel.open()) {
            return connectsToListener(probe, port);
        } catch (IOException e) {
            return false;
        }
    }

    static boolean isConnectRefused(int port) {
        try (SocketChannel probe = SocketChannel.open()) {
            return !connectsToListener(probe, port);
        } catch (ConnectException e) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static boolean connectsToListener(SocketChannel probe, int port) throws IOException {
        probe.socket().setSoLinger(true, 0);
        probe.socket().connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MILLIS);
        return probe.socket().getLocalPort() != port;
    }
}
