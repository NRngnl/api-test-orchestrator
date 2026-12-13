package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.process.CommandResult;
import io.vtz.apitest.domain.process.ExecCommandSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ProcessCommandRunnerTest {
    private static final Duration COMMAND_BOUND = Duration.ofSeconds(30);

    @Test
    void mergesEnvStreamsLinesAndReturnsExitCodeWithCombinedOutput() {
        List<LogEvent> streamed = new ArrayList<>();
        ExecCommandSpec spec = new ExecCommandSpec(
                List.of("sh", "-c",
                        "echo out; echo err 1>&2; echo home=[$HOME]; echo fileonly=$FILE_ONLY; echo foo=$FOO; exit 3"),
                null,
                Map.of("HOME", "should-not-win", "FILE_ONLY", "file-value"),
                Map.of("FOO", "override-wins"));

        CommandResult result = new ProcessCommandRunner().run(spec, streamed::add);

        assertEquals(3, result.exitCode());
        assertTrue(result.output().contains("out"), "stdout captured");
        assertTrue(result.output().contains("err"), "stderr merged via redirectErrorStream");
        assertTrue(result.output().contains("fileonly=file-value"), "file default applied when absent from parent env");
        assertFalse(result.output().contains("home=[should-not-win]"), "file default must not overwrite inherited parent env");
        assertTrue(result.output().contains("foo=override-wins"), "override always wins");
        assertTrue(streamed.size() >= 5, "each output line streamed as a LogEvent");
    }

    @Test
    void slowLogConsumerDoesNotBlockProcessOutputDrain() {
        ExecCommandSpec spec = new ExecCommandSpec(
                List.of("sh", "-c", "echo first; echo second; echo third"),
                null,
                Map.of(),
                Map.of());

        try (BlockingConsumer<LogEvent> blockedConsumer = new BlockingConsumer<>()) {
            CommandResult result = new ProcessCommandRunner().run(spec, blockedConsumer);

            assertEquals(0, result.exitCode());
            assertTrue(result.output().contains("first"));
            assertTrue(result.output().contains("third"));
        }
    }

    @Test
    void stdinReadingCommandDoesNotBlockForever() {
        ExecCommandSpec spec = new ExecCommandSpec(
                List.of("sh", "-c", "read ignored; echo after-eof"),
                null,
                Map.of(),
                Map.of(),
                COMMAND_BOUND);

        CommandResult result = new ProcessCommandRunner().run(spec, event -> {
        });

        assertEquals(0, result.exitCode());
        assertTrue(result.output().contains("after-eof"));
    }

    @Test
    void commandTimeoutKillsNonTerminatingProcess() {
        ExecCommandSpec spec = new ExecCommandSpec(
                List.of("sh", "-c", "tail -f /dev/null"),
                null,
                Map.of(),
                Map.of(),
                Duration.ofSeconds(1));

        IllegalStateException error = assertTimeout(Duration.ofSeconds(15), () -> assertThrows(IllegalStateException.class,
                () -> new ProcessCommandRunner().run(spec, event -> {
                })));

        assertTrue(error.getMessage().contains("Command timed out after"));
    }

    @Test
    void runsCommandWithNullLogConsumerAndCapturesCombinedOutput() {
        ExecCommandSpec spec = new ExecCommandSpec(
                List.of("sh", "-c", "echo out-only; echo err-only 1>&2; exit 2"),
                null,
                Map.of(),
                Map.of());

        CommandResult result = new ProcessCommandRunner().run(spec, null);

        assertEquals(2, result.exitCode());
        assertTrue(result.output().contains("out-only"));
        assertTrue(result.output().contains("err-only"));
    }

    @Test
    void outputReaderUsesDaemonPlatformThreadWithoutPinningVirtualThreads(@TempDir Path tempDir) throws Exception {
        Path gate = tempDir.resolve("gate");
        ExecCommandSpec spec = new ExecCommandSpec(
                List.of("sh", "-c", "echo ready; while [ ! -e '" + gate + "' ]; do sleep 0.02; done"),
                null,
                Map.of(),
                Map.of(),
                COMMAND_BOUND);
        CountDownLatch ready = new CountDownLatch(1);
        FutureTask<CommandResult> runTask = new FutureTask<>(() -> new ProcessCommandRunner().run(spec, event -> {
            if ("ready".equals(event.raw())) {
                ready.countDown();
            }
        }));
        Thread runnerThread = Thread.ofPlatform().daemon(true).start(runTask);
        try {
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            List<Thread> readerThreads = Thread.getAllStackTraces().keySet().stream()
                    .filter(thread -> "ato-command-output-reader".equals(thread.getName()))
                    .toList();
            assertFalse(readerThreads.isEmpty(), "output reader must be a platform thread");
            assertTrue(readerThreads.stream().allMatch(thread -> !thread.isVirtual() && thread.isDaemon()));

            CountDownLatch virtualTaskDone = new CountDownLatch(1);
            Thread.ofVirtual().start(virtualTaskDone::countDown);
            assertTrue(virtualTaskDone.await(1, TimeUnit.SECONDS));
        } finally {
            Files.createFile(gate);
        }

        CommandResult result = runTask.get(10, TimeUnit.SECONDS);
        runnerThread.join(10_000);
        assertEquals(0, result.exitCode());
        assertTrue(result.output().contains("ready"));
    }
}
