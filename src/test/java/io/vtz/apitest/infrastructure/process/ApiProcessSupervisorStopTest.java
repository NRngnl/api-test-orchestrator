package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.domain.process.ApiProcessSpec;
import io.vtz.apitest.testsupport.LiveProcesses;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 90, unit = TimeUnit.SECONDS)
class ApiProcessSupervisorStopTest {
    private static final long BOUND_SECONDS = 30;

    @TempDir
    Path directory;

    private final BlockingQueue<String> stdout = new LinkedBlockingQueue<>();
    private final ApiProcessSupervisor supervisor = new ApiProcessSupervisor();

    @Test
    @EnabledOnOs(OS.LINUX)
    void stopTerminatesTheWholeProcessTree() throws InterruptedException, IOException {
        start("sleep 600 & echo $!; wait");
        long grandchild = Long.parseLong(awaitLine());
        assertTrue(LiveProcesses.isLive(grandchild));

        supervisor.stop(Duration.ofSeconds(BOUND_SECONDS));

        assertFalse(LiveProcesses.isLive(grandchild));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void stopTerminatesChildrenRecordedBeforeTheRootExitedAndLeftThemBehind() throws InterruptedException, IOException {
        Path gate = directory.resolve("gate");
        start("sleep 600 & echo $!; while [ ! -e '" + gate + "' ]; do sleep 0.05; done; exit 4");
        long grandchild = Long.parseLong(awaitLine());
        assertTrue(supervisor.isRunning());
        Files.createFile(gate);
        awaitExit();
        assertTrue(LiveProcesses.isLive(grandchild));

        supervisor.stop(Duration.ofSeconds(BOUND_SECONDS));

        assertFalse(LiveProcesses.isLive(grandchild));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void stopKillsProcessesThatIgnoreTerminationAfterTheGracePeriod() throws InterruptedException, IOException {
        start("trap '' TERM; sleep 600 & echo $!; wait");
        long grandchild = Long.parseLong(awaitLine());

        int exitCode = supervisor.stop(Duration.ofMillis(200));

        assertEquals(137, exitCode);
        assertFalse(LiveProcesses.isLive(grandchild));
    }

    @Test
    void stopReturnsTheExitCodeOfAnAppThatHandlesTermination() throws InterruptedException {
        start("trap 'exit 5' TERM; echo ready; while true; do sleep 0.05; done");
        awaitLine();

        assertEquals(5, supervisor.stop(Duration.ofSeconds(BOUND_SECONDS)));
    }

    @Test
    void exitCodeIsAvailableOnceTheProcessExitsAndAfterStop() throws InterruptedException {
        assertEquals(OptionalInt.empty(), supervisor.exitCode());
        start("exit 7");
        awaitExit();

        assertEquals(OptionalInt.of(7), supervisor.exitCode());
        supervisor.stop();
        assertEquals(OptionalInt.of(7), supervisor.exitCode());
    }

    @Test
    void outputPrintedBeforeExitIsDeliveredWhenStopReturns() throws InterruptedException {
        start("echo one; echo two >&2; echo three; exit 3");
        awaitExit();

        supervisor.stop();

        assertEquals(Set.of("one", "two", "three"), Set.copyOf(stdout));
    }

    @Test
    void stopWithoutAStartedProcessDoesNothing() {
        assertEquals(0, supervisor.stop(Duration.ofSeconds(1)));
    }

    private void start(String script) {
        supervisor.start(
                new ApiProcessSpec(List.of("/bin/sh", "-c", script), null, URI.create("http://127.0.0.1:1"),
                        Duration.ofSeconds(1), Duration.ofMillis(10), Map.of()),
                event -> stdout.add(event.raw()),
                stdout::add);
    }

    private String awaitLine() throws InterruptedException {
        String line = stdout.poll(BOUND_SECONDS, TimeUnit.SECONDS);
        assertNotNull(line, "no output within " + BOUND_SECONDS + " s");
        return line;
    }

    private void awaitExit() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BOUND_SECONDS);
        while (supervisor.exitCode().isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(supervisor.exitCode().isPresent(), "process did not exit within " + BOUND_SECONDS + " s");
    }
}
