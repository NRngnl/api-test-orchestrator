package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs(OS.LINUX)
class KarateMockServerRegistryReservationTest {
    private static final String FEATURE = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
    private static final long UNREACHABLE_WAIT_CAP_MILLIS = 600_000;

    @Test
    void fixedPortStaysRefusingAndReservedAfterStopAndRestartsOnIt() throws IOException {
        int port = TestPorts.available();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            registry.stop(registry.start(spec(port)).id());

            assertTrue(MockPortProbe.isConnectRefused(port));
            assertFalse(TestPorts.canBindWithoutReuse(port));
            RunningMockServer restarted = registry.start(spec(port));
            assertEquals(port, restarted.port());
            assertTrue(MockPortProbe.hasActiveListener(port));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void dynamicPortIsNotReservedAfterStop() throws IOException {
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        RunningMockServer running = registry.start(MockServerSpec.dynamicPort(FEATURE, StopMode.FAST, false));

        registry.stop(running.id());

        assertTrue(MockPortProbe.isConnectRefused(running.port()));
        assertTrue(TestPorts.canBindWithoutReuse(running.port()));
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void startFailsFastOnAForeignListenerAndSucceedsOnceItIsGone() throws IOException {
        int port = TestPorts.available();
        KarateMockServerRegistry registry = new KarateMockServerRegistry(new MockPortGate(UNREACHABLE_WAIT_CAP_MILLIS));
        try {
            try (ServerSocket foreign = new ServerSocket(port)) {
                IllegalStateException error =
                        assertThrows(IllegalStateException.class, () -> registry.start(spec(port)));

                assertTrue(error.getMessage().contains("active listener"), error.getMessage());
            }
            assertTrue(registry.runningServers().isEmpty());

            registry.stop(registry.start(spec(port)).id());

            assertFalse(TestPorts.canBindWithoutReuse(port));
        } finally {
            registry.stopAll();
        }
    }

    @Test
    void startThatCouldNotReserveTheHeldPortReservesItAfterTheMockStops() throws Exception {
        int port = TestPorts.available();
        Socket foreign = new Socket();
        foreign.setReuseAddress(false);
        foreign.bind(new InetSocketAddress(port));
        KarateMockServerRegistry registry = new KarateMockServerRegistry(new ReleasingForeignSocketOnBindWait(foreign));
        try {
            RunningMockServer running = registry.start(spec(port));

            registry.stop(running.id());

            assertFalse(TestPorts.canBindWithoutReuse(port));
        } finally {
            registry.stopAll();
            foreign.close();
        }
    }

    @Test
    void startReservesTheFixedPortEvenWhenTheMockFailsToStart() throws IOException {
        int port = TestPorts.available();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        MockServerSpec missingFeature = new MockServerSpec(
                "no-such-mock.feature", port, false, null, null, null, true, true, Map.of(), StopMode.FAST, false);

        assertThrows(RuntimeException.class, () -> registry.start(missingFeature));

        assertFalse(TestPorts.canBindWithoutReuse(port));
        registry.closeReservations();
    }

    @Test
    void reservePortsPreReservesFixedPortsBeforeFirstStartAndAllowsMockBinding() throws IOException {
        int first = TestPorts.available();
        int second = TestPorts.available();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try {
            registry.reservePorts(List.of(first, second));

            assertFalse(TestPorts.canBindWithoutReuse(first));
            assertFalse(TestPorts.canBindWithoutReuse(second));
            assertTrue(MockPortProbe.isConnectRefused(first));
            assertEquals(first, registry.start(spec(first)).port());
        } finally {
            registry.stopAll();
            registry.closeReservations();
        }
        assertTrue(TestPorts.canBindWithoutReuse(first));
        assertTrue(TestPorts.canBindWithoutReuse(second));
    }

    private static final class ReleasingForeignSocketOnBindWait extends MockPortGate {
        private final Socket foreign;

        ReleasingForeignSocketOnBindWait(Socket foreign) {
            this.foreign = foreign;
        }

        @Override
        void awaitBindable(int port, BooleanSupplier aborted) {
            close(foreign);
            super.awaitBindable(port, aborted);
        }
    }

    private static void close(Socket socket) {
        try {
            socket.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static MockServerSpec spec(int port) {
        return new MockServerSpec(FEATURE, port, false, null, null, null, true, true, Map.of(), StopMode.FAST, false);
    }
}
