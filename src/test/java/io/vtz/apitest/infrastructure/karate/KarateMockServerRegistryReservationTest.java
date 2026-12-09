package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs(OS.LINUX)
class KarateMockServerRegistryReservationTest {
    private static final String FEATURE = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();
    private static final long LONG_WAIT_CAP_MILLIS = 20_000;
    private static final long FAIL_FAST_LIMIT_MILLIS = 2_000;
    private static final long FOREIGN_RELEASE_DELAY_MILLIS = 300;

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
    void startFailsFastOnAForeignListenerAndSucceedsOnceItIsGone() throws IOException {
        int port = TestPorts.available();
        KarateMockServerRegistry registry = new KarateMockServerRegistry(new MockPortGate(LONG_WAIT_CAP_MILLIS));
        try {
            long startNanos = System.nanoTime();
            try (ServerSocket foreign = new ServerSocket(port)) {
                assertThrows(IllegalStateException.class, () -> registry.start(spec(port)));
            }
            long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
            assertTrue(elapsedMillis < FAIL_FAST_LIMIT_MILLIS, "start took " + elapsedMillis + "ms");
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
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        Socket foreign = new Socket();
        foreign.setReuseAddress(false);
        foreign.bind(new InetSocketAddress(port));
        CompletableFuture<Void> released = CompletableFuture.runAsync(
                () -> close(foreign), CompletableFuture.delayedExecutor(FOREIGN_RELEASE_DELAY_MILLIS, TimeUnit.MILLISECONDS));
        try {
            RunningMockServer running = registry.start(spec(port));
            released.get(5, TimeUnit.SECONDS);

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
