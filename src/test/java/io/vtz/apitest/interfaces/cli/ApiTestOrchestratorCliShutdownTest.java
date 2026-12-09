package io.vtz.apitest.interfaces.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.vtz.apitest.testsupport.LiveProcesses;
import io.vtz.apitest.testsupport.StubHttpApp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 180, unit = TimeUnit.SECONDS)
class ApiTestOrchestratorCliShutdownTest {
    private static final long BOUND_SECONDS = 90;

    @TempDir
    Path directory;

    @Test
    void sigtermStopsTheWholeProcessTreeOfAStartedApp() throws Exception {
        Path appPid = directory.resolve("app.pid");
        Path childPid = directory.resolve("child.pid");
        int port = StubHttpApp.freePort();
        List<String> command = StubHttpApp.shellThenServe(
                "sleep 600 & echo $! > '%s'; echo $$ > '%s'".formatted(childPid, appPid), port, directory);
        Path config = Files.writeString(directory.resolve("ato.yml"), """
                apps:
                  orders:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthIntervalMillis: 50
                """.formatted(new ObjectMapper().writeValueAsString(command), port));
        Path ready = directory.resolve("ready");
        Process cli = probe(ready, "run", "--config", config.toString(), "--no-color", directory.toString());

        awaitFile(ready);
        long app = Long.parseLong(Files.readString(appPid).trim());
        long child = Long.parseLong(Files.readString(childPid).trim());
        assertTrue(LiveProcesses.isLive(app));
        assertTrue(LiveProcesses.isLive(child));

        cli.destroy();

        assertTrue(cli.waitFor(BOUND_SECONDS, TimeUnit.SECONDS), "ato did not exit after SIGTERM");
        awaitGone(app);
        awaitGone(child);
    }

    @Test
    void sigtermKillsAnAppThatIgnoresSigtermDespiteALongStopGrace() throws Exception {
        Path appPid = directory.resolve("app.pid");
        int port = StubHttpApp.freePort();
        List<String> command = StubHttpApp.shellThenServe("trap '' TERM; echo $$ > '%s'".formatted(appPid), port, directory);
        Path config = Files.writeString(directory.resolve("ato.yml"), """
                apps:
                  orders:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthIntervalMillis: 50
                    stopGraceSeconds: 600
                """.formatted(new ObjectMapper().writeValueAsString(command), port));
        Path ready = directory.resolve("ready");
        Process cli = probe(ready, "run", "--config", config.toString(), "--no-color", directory.toString());

        awaitFile(ready);
        long app = Long.parseLong(Files.readString(appPid).trim());
        assertTrue(LiveProcesses.isLive(app));

        cli.destroy();

        assertTrue(cli.waitFor(BOUND_SECONDS, TimeUnit.SECONDS), "ato did not exit after SIGTERM");
        awaitGone(app);
    }

    @Test
    void aHangingShutdownActionDoesNotKeepTheJvmAlive() throws Exception {
        Path ready = directory.resolve("ready");
        Process process = probe(ready, "hang");

        awaitFile(ready);
        process.destroy();

        assertTrue(process.waitFor(BOUND_SECONDS, TimeUnit.SECONDS), "JVM stayed alive past the shutdown bound");
    }

    private Process probe(Path ready, String mode, String... cliArgs) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                StubHttpApp.javaBinary(), "-cp", System.getProperty("java.class.path"),
                ShutdownProbeMain.class.getName(), ready.toString(), mode));
        command.addAll(List.of(cliArgs));
        return new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(directory.resolve("probe-" + mode + ".log").toFile())
                .start();
    }

    private static void awaitFile(Path file) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BOUND_SECONDS);
        while (!Files.exists(file) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(Files.exists(file), file + " did not appear");
    }

    private static void awaitGone(long pid) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BOUND_SECONDS);
        while (LiveProcesses.isLive(pid) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertFalse(LiveProcesses.isLive(pid), "process " + pid + " is still running");
    }
}
