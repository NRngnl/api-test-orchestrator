package io.vtz.apitest.infrastructure.karate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs(OS.LINUX)
class MockPortReservationsTest {
    @Test
    void reservedPortRefusesConnectionsAndRejectsBindsWithoutReuse() throws IOException {
        int port = TestPorts.available();
        MockPortReservations reservations = new MockPortReservations();

        assertTrue(reservations.reserve(port));

        assertTrue(MockPortProbe.isConnectRefused(port));
        assertFalse(TestPorts.canBindWithoutReuse(port));
    }

    @Test
    void reservedPortStillAcceptsAListenerWithReuse() throws IOException {
        int port = TestPorts.available();
        new MockPortReservations().reserve(port);

        try (ServerSocket listener = new ServerSocket(port)) {
            assertTrue(MockPortProbe.hasActiveListener(listener.getLocalPort()));
        }
    }

    @Test
    void reservingTwiceKeepsTheSamePortHeld() throws IOException {
        int port = TestPorts.available();
        MockPortReservations reservations = new MockPortReservations();

        assertTrue(reservations.reserve(port));
        assertTrue(reservations.reserve(port));

        assertFalse(TestPorts.canBindWithoutReuse(port));
    }

    @Test
    void reserveFailsWhenAForeignListenerHoldsThePort() throws IOException {
        try (ServerSocket foreign = new ServerSocket(0)) {
            assertFalse(new MockPortReservations().reserve(foreign.getLocalPort()));
        }
    }

    @Test
    void reserveFailsWhenAForeignSocketBoundWithoutReuseHoldsThePort() throws IOException {
        int port = TestPorts.available();
        try (Socket foreign = new Socket()) {
            foreign.setReuseAddress(false);
            foreign.bind(new InetSocketAddress(port));

            assertDoesNotThrow(() -> assertFalse(new MockPortReservations().reserve(port)));
        }
    }

    @Test
    void portZeroIsNeverReserved() {
        assertFalse(new MockPortReservations().reserve(0));
    }

    @Test
    void closeReleasesReservedPlaceholders() throws IOException {
        int port = TestPorts.available();
        MockPortReservations reservations = new MockPortReservations();
        assertTrue(reservations.reserve(port));
        assertFalse(TestPorts.canBindWithoutReuse(port));

        reservations.close();

        assertTrue(TestPorts.canBindWithoutReuse(port));
    }
}
