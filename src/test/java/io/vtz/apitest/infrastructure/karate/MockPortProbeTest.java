package io.vtz.apitest.infrastructure.karate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.SocketChannel;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MockPortProbeTest {
    @Test
    void aConnectionFromThePortToItselfIsNotAListener() throws IOException {
        int port = TestPorts.available();
        try (SocketChannel probe = SocketChannel.open()) {
            probe.bind(new InetSocketAddress("127.0.0.1", port));

            assertFalse(MockPortProbe.connectsToListener(probe, port));
        }
    }

    @Test
    void aConnectionToABoundListenerIsAListener() throws IOException {
        try (ServerSocket listener = new ServerSocket(0); SocketChannel probe = SocketChannel.open()) {
            assertTrue(MockPortProbe.connectsToListener(probe, listener.getLocalPort()));
        }
    }

    @Test
    void probesFollowTheListenerThroughBindAndClose() throws IOException {
        int port;
        try (ServerSocket listener = new ServerSocket(0)) {
            port = listener.getLocalPort();

            assertTrue(MockPortProbe.hasActiveListener(port));
            assertFalse(MockPortProbe.isConnectRefused(port));
        }

        assertFalse(MockPortProbe.hasActiveListener(port));
        assertTrue(MockPortProbe.isConnectRefused(port));
    }

    @Test
    void detectsActiveListenerBoundOnlyToIpv6Loopback() throws IOException {
        int port = TestPorts.available();
        ServerSocket ipv6Listener;
        try {
            ipv6Listener = new ServerSocket();
            ipv6Listener.bind(new InetSocketAddress("::1", port));
        } catch (IOException ipv6Unavailable) {
            assumeTrue(false, "IPv6 loopback unavailable: " + ipv6Unavailable.getMessage());
            return;
        }
        try (ipv6Listener) {
            assertTrue(MockPortProbe.hasActiveListener(port));
            assertFalse(MockPortProbe.isConnectRefused(port));
        }
        assertFalse(MockPortProbe.hasActiveListener(port));
        assertTrue(MockPortProbe.isConnectRefused(port));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void aSelfConnectedProbeLeavesNoTimeWaitSocketOnThePort() throws IOException {
        int port = TestPorts.available();
        try (SocketChannel probe = SocketChannel.open()) {
            probe.bind(new InetSocketAddress("127.0.0.1", port));
            MockPortProbe.connectsToListener(probe, port);
        }

        OptionalInt timeWaitSockets = TestPorts.timeWaitSocketsInvolving(port);
        assumeTrue(timeWaitSockets.isPresent(), "socket tables are not readable");
        assertEquals(0, timeWaitSockets.getAsInt());
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void probingALiveListenerLeavesNoTimeWaitSocketOnThePort() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            int port = listener.getLocalPort();
            CompletableFuture<Void> serverSideDone = CompletableFuture.runAsync(() -> closeWhenClientIsDone(listener));

            assertTrue(MockPortProbe.hasActiveListener(port));
            serverSideDone.get(30, TimeUnit.SECONDS);

            OptionalInt timeWaitSockets = TestPorts.timeWaitSocketsInvolving(port);
            assumeTrue(timeWaitSockets.isPresent(), "socket tables are not readable");
            assertEquals(0, timeWaitSockets.getAsInt());
        }
    }

    private static void closeWhenClientIsDone(ServerSocket listener) {
        try (Socket client = listener.accept()) {
            client.getInputStream().readAllBytes();
        } catch (IOException clientReset) {
            return;
        }
    }
}
