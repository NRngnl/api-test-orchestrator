package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.application.port.AppEventsPort;
import io.vtz.apitest.application.port.HealthProbePort;
import io.vtz.apitest.application.service.AppEnvironment;
import io.vtz.apitest.application.service.AppLauncher;
import io.vtz.apitest.application.service.AppStartException;
import io.vtz.apitest.application.service.DotenvParser;
import io.vtz.apitest.application.service.RunningApps;
import io.vtz.apitest.domain.app.AppCrash;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.app.HealthCheck;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.testsupport.LiveProcesses;
import io.vtz.apitest.testsupport.StubHttpApp;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 90, unit = TimeUnit.SECONDS)
class AppLauncherLiveTest {
    private static final long BOUND_SECONDS = 30;

    @TempDir
    Path directory;

    private final List<String> output = new CopyOnWriteArrayList<>();

    @Test
    void refusedConnectionsAreRetriedUntilTheAppListens() throws IOException {
        int port = StubHttpApp.freePort();
        Path gate = directory.resolve("gate");
        AppSpec app = http("orders", port, StubHttpApp.shellThenServe(
                "while [ ! -e '" + gate + "' ]; do sleep 0.05; done", port, directory), Duration.ofSeconds(BOUND_SECONDS));
        int[] refusals = {0};
        HealthProbe real = new HealthProbe();
        HealthProbePort gatedProbe = check -> {
            boolean healthy = real.isHealthy(check);
            if (!healthy && ++refusals[0] == 3) {
                createFile(gate);
            }
            return healthy;
        };

        try (RunningApps running = launcher(gatedProbe, Map.of()).start(List.of(app))) {
            assertTrue(refusals[0] >= 3);
            assertEquals(List.of(), running.crashes());
        }
    }

    @Test
    void appThatNeverListensFailsAtItsHealthTimeoutAndIsStopped() throws IOException {
        AppSpec app = http("silent", StubHttpApp.freePort(), List.of("/bin/sh", "-c", "sleep 600"), Duration.ofMillis(500));

        AppStartException error = assertThrows(AppStartException.class,
                () -> launcher(new HealthProbe(), Map.of()).start(List.of(app)));

        assertEquals("silent", error.app());
        assertTrue(error.getMessage().startsWith("failed to become ready: http://127.0.0.1:"), error.getMessage());
    }

    @Test
    void appThatExitsBeforeListeningFailsFastWithNameCodeAndLastOutput() throws IOException {
        AppSpec app = http("broken", StubHttpApp.freePort(),
                List.of("/bin/sh", "-c", "echo first line; echo boom >&2; exit 3"), Duration.ofSeconds(600));

        AppStartException error = assertThrows(AppStartException.class,
                () -> launcher(new HealthProbe(), Map.of()).start(List.of(app)));

        assertEquals("broken", error.app());
        assertTrue(error.getMessage().contains("exited with code 3"), error.getMessage());
        assertTrue(error.getMessage().contains("first line"), error.getMessage());
        assertTrue(error.getMessage().contains("boom"), error.getMessage());
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void appThatExitsBeforeListeningLeavesNoRecordedChildBehind() throws IOException {
        Path gate = directory.resolve("exit-gate");
        AppSpec app = http("broken", StubHttpApp.freePort(), List.of("/bin/sh", "-c",
                "sleep 600 & echo child:$!; while [ ! -e '" + gate + "' ]; do sleep 0.05; done; exit 3"), Duration.ofSeconds(600));
        boolean[] childSeen = {false};
        HealthProbePort probe = check -> {
            if (childSeen[0] && !Files.exists(gate)) {
                createFile(gate);
            }
            childSeen[0] = output.stream().anyMatch(line -> line.startsWith("child:"));
            return false;
        };

        assertThrows(AppStartException.class, () -> launcher(probe, Map.of()).start(List.of(app)));

        long child = output.stream().filter(line -> line.startsWith("child:"))
                .mapToLong(line -> Long.parseLong(line.substring("child:".length()))).findFirst().orElseThrow();
        assertFalse(LiveProcesses.isLive(child));
    }

    @Test
    void appExitingAfterItIsHealthyIsReportedAsCrashWithItsExitCode() throws IOException, InterruptedException {
        Path gate = directory.resolve("crash-gate");
        AppSpec app = http("flaky", StubHttpApp.freePort(), List.of("/bin/sh", "-c",
                "while [ ! -e '" + gate + "' ]; do sleep 0.05; done; exit 4"), Duration.ofSeconds(BOUND_SECONDS));

        try (RunningApps running = launcher(check -> true, Map.of()).start(List.of(app))) {
            assertEquals(List.of(), running.crashes());
            createFile(gate);

            assertEquals(List.of(new AppCrash("flaky", 4)), awaitCrashes(running));
        }
    }

    @Test
    void environmentLayersFollowTheDocumentedPrecedence() throws IOException {
        int port = StubHttpApp.freePort();
        Path envFile = Files.writeString(directory.resolve("app.env"), "PATH=from-file\nFILE_ONLY=file\n");
        AppSpec base = http("layered", port, StubHttpApp.shellThenServe(
                "echo \"layers:$PATH:$FILE_ONLY:$ENV_ONLY\"", port, directory), Duration.ofSeconds(BOUND_SECONDS));
        AppSpec app = new AppSpec(base.name(), base.command(), null, envFile,
                Map.of("PATH", "from-environment", "ENV_ONLY", "environment"), Map.of("PATH", "from-db"),
                Map.of(), base.baseUrl(), base.health(), null, List.of());

        try (RunningApps running = launcher(new HealthProbe(), System.getenv()).start(List.of(app))) {
            assertTrue(running.crashes().isEmpty());
        }

        assertTrue(output.contains("layers:from-db:file:environment"), output.toString());
    }

    @Test
    void missingEnvFileFailsTheStartNamingTheFile() throws IOException {
        Path missing = directory.resolve("absent.env");
        AppSpec base = http("orders", StubHttpApp.freePort(), List.of("/bin/sh", "-c", "sleep 600"), Duration.ofSeconds(BOUND_SECONDS));
        AppSpec app = new AppSpec(base.name(), base.command(), null, missing, null, null, null, base.baseUrl(), base.health(), null, null);

        AppStartException error = assertThrows(AppStartException.class,
                () -> launcher(new HealthProbe(), Map.of()).start(List.of(app)));

        assertEquals("orders", error.app());
        assertEquals("failed to start: Failed to read env file: " + missing, error.getMessage());
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void stopLeavesNoAppProcessRunning() throws IOException {
        int port = StubHttpApp.freePort();
        AppSpec app = http("orders", port, StubHttpApp.shellThenServe("echo \"pid:$$\"", port, directory),
                Duration.ofSeconds(BOUND_SECONDS));
        RunningApps running = launcher(new HealthProbe(), Map.of()).start(List.of(app));

        running.stop();

        long pid = output.stream().filter(line -> line.startsWith("pid:")).mapToLong(line -> Long.parseLong(line.substring(4))).findFirst().orElseThrow();
        assertFalse(LiveProcesses.isLive(pid));
    }

    private AppLauncher launcher(HealthProbePort probe, Map<String, String> inherited) {
        AppEventsPort events = new AppEventsPort() {
            @Override
            public void starting(AppSpec app) {
            }

            @Override
            public void ready(AppSpec app) {
            }

            @Override
            public void stdout(String app, LogEvent event) {
                output.add(event.raw());
            }

            @Override
            public void stderr(String app, String line) {
                output.add(line);
            }
        };
        return new AppLauncher(ApiProcessSupervisor::new, probe,
                new AppEnvironment(new DotenvParser(), inherited, UnaryOperator.identity(), true), events,
                action -> () -> {
                });
    }

    private static AppSpec http(String name, int port, List<String> command, Duration healthTimeout) {
        URI baseUrl = URI.create("http://127.0.0.1:" + port);
        return new AppSpec(name, command, null, null, Map.of(), Map.of(), Map.of(), baseUrl,
                new HealthCheck(HealthCheck.Kind.HTTP, baseUrl.resolve("/"), healthTimeout, Duration.ofMillis(25)),
                Duration.ofSeconds(BOUND_SECONDS), List.of());
    }

    private static List<AppCrash> awaitCrashes(RunningApps running) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BOUND_SECONDS);
        while (running.crashes().isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        return running.crashes();
    }

    private static void createFile(Path file) {
        try {
            Files.createFile(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
