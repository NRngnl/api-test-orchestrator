package io.vtz.apitest.interfaces.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.vtz.apitest.application.port.ApiProcessPort;
import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.domain.test.TestRunResult;
import io.vtz.apitest.infrastructure.process.ApiProcessSupervisor;
import io.vtz.apitest.testsupport.StubHttpApp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 120, unit = TimeUnit.SECONDS)
class ApiTestOrchestratorCliAppsTest {
    private static final String CONFIG_PROPERTY = "ato.config";
    private static final long BOUND_SECONDS = 30;
    private static final TestRunResult PASSED = new TestRunResult(1, 0, 1, 0, Duration.ZERO, null, List.of(), List.of());

    @TempDir
    Path directory;

    private final List<ApiProcessSupervisor> supervisors = new CopyOnWriteArrayList<>();
    private final AtomicInteger karateRuns = new AtomicInteger();
    private String savedConfigProperty;
    private PrintStream savedOut;
    private PrintStream savedErr;
    private ByteArrayOutputStream out;
    private ByteArrayOutputStream err;

    @BeforeEach
    void captureProcessState() {
        savedConfigProperty = System.getProperty(CONFIG_PROPERTY);
        savedOut = System.out;
        savedErr = System.err;
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreProcessState() {
        System.setOut(savedOut);
        System.setErr(savedErr);
        if (savedConfigProperty == null) {
            System.clearProperty(CONFIG_PROPERTY);
        } else {
            System.setProperty(CONFIG_PROPERTY, savedConfigProperty);
        }
    }

    @Test
    void appCrashDuringTheRunFailsTheRunWithOneEngineErrorLine() throws IOException {
        int port = StubHttpApp.freePort();
        ApiTestOrchestratorCli cli = cli("""
                apps:
                  orders:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthIntervalMillis: 50
                """.formatted(json(StubHttpApp.serve(port, directory)), port));
        cli.karateRunner = request -> {
            ProcessHandle.current().children().forEach(ProcessHandle::destroyForcibly);
            awaitExit(supervisors.getFirst());
            return PASSED;
        };

        int exitCode = cli.call();

        List<String> errorLines = out.toString(StandardCharsets.UTF_8).lines().filter(line -> line.startsWith("[engine:error]")).toList();
        assertEquals(1, exitCode);
        assertEquals(List.of("[engine:error] app 'orders' exited with code 137 during the run"), errorLines);
    }

    @Test
    void appOutputCarriesTheNameOfItsApp() throws IOException {
        int port = StubHttpApp.freePort();
        ApiTestOrchestratorCli cli = cli("""
                apps:
                  orders:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthIntervalMillis: 50
                """.formatted(json(StubHttpApp.shellThenServe("echo hello from orders", port, directory)), port));
        cli.karateRunner = countingRunner();

        int exitCode = cli.call();

        String output = out.toString(StandardCharsets.UTF_8);
        assertEquals(0, exitCode);
        assertTrue(output.contains("[orders] hello from orders"), output);
        assertTrue(output.contains("[orders] starting: "), output);
        assertTrue(output.contains("✅ orders is ready: http://127.0.0.1:" + port + "/"), output);
    }

    @Test
    void appThatExitsBeforeItIsHealthyStopsTheRunBeforeKarateStarts() throws IOException {
        ApiTestOrchestratorCli cli = cli("""
                apps:
                  broken:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthTimeout: 600
                """.formatted(json(List.of("/bin/sh", "-c", "echo cannot bind; exit 3")), StubHttpApp.freePort()));
        cli.karateRunner = countingRunner();

        int exitCode = cli.call();

        String errors = err.toString(StandardCharsets.UTF_8);
        assertEquals(1, exitCode);
        assertEquals(0, karateRuns.get());
        assertTrue(errors.contains("[broken] exited with code 3 before it became ready"), errors);
        assertTrue(errors.contains("cannot bind"), errors);
    }

    @Test
    void legacyApiConfigStartsOneAppWithTheApiPrefixAndTcpHealth() throws IOException {
        int port = StubHttpApp.freePort();
        ApiTestOrchestratorCli cli = cli("""
                api:
                  command: %s
                  healthUrl: http://127.0.0.1:%d/
                  healthIntervalMillis: 50
                """.formatted(json(StubHttpApp.shellThenServe("echo hello from api", port, directory)), port));
        cli.karateRunner = countingRunner();

        int exitCode = cli.call();

        String output = out.toString(StandardCharsets.UTF_8);
        assertEquals(0, exitCode);
        assertEquals(1, karateRuns.get());
        assertTrue(output.contains("[api] starting: "), output);
        assertTrue(output.contains("✅ API is ready: http://127.0.0.1:" + port + "/"), output);
        assertTrue(output.contains("[api] hello from api"), output);
    }

    @Test
    void legacyApiThatNeverListensReportsTheLegacyReadinessFailure() throws IOException {
        int port = StubHttpApp.freePort();
        ApiTestOrchestratorCli cli = cli("""
                api:
                  command: ["/bin/sh", "-c", "sleep 600"]
                  healthUrl: http://127.0.0.1:%d/
                  healthTimeoutSeconds: 1
                  healthIntervalMillis: 50
                """.formatted(port));
        cli.karateRunner = countingRunner();

        int exitCode = cli.call();

        assertEquals(1, exitCode);
        assertEquals(0, karateRuns.get());
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("[api] failed to become ready: http://127.0.0.1:" + port + "/"));
    }

    @Test
    void invalidAppsConfigIsReportedWithoutStartingAnything() throws IOException {
        ApiTestOrchestratorCli cli = cli("""
                apps:
                  orders:
                    command: ["/bin/true"]
                    baseUrl: http://127.0.0.1:1
                    dependsOn: [billing]
                  billing:
                    command: ["/bin/true"]
                    baseUrl: http://127.0.0.1:2
                    dependsOn: [orders]
                """);
        cli.karateRunner = countingRunner();

        int exitCode = cli.call();

        assertEquals(1, exitCode);
        assertEquals(0, karateRuns.get());
        assertEquals(0, supervisors.size());
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("[engine:error] Dependency cycle between apps: orders -> billing -> orders"));
    }

    @Test
    void noApiFlagSkipsEveryConfiguredApp() throws IOException {
        ApiTestOrchestratorCli cli = cli("""
                apps:
                  orders:
                    command: ["/bin/true"]
                    baseUrl: http://127.0.0.1:1
                """);
        cli.noApi = true;
        cli.karateRunner = countingRunner();

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(1, karateRuns.get());
        assertEquals(0, supervisors.size());
    }

    private ApiTestOrchestratorCli cli(String config) throws IOException {
        ApiTestOrchestratorCli cli = new ApiTestOrchestratorCli();
        cli.configPath = Files.writeString(directory.resolve("ato.yml"), config);
        cli.paths = List.of(directory.toString());
        cli.noColor = true;
        cli.processes = () -> {
            ApiProcessSupervisor supervisor = new ApiProcessSupervisor();
            supervisors.add(supervisor);
            return supervisor;
        };
        return cli;
    }

    private KarateRunnerPort countingRunner() {
        return request -> {
            karateRuns.incrementAndGet();
            return PASSED;
        };
    }

    private static void awaitExit(ApiProcessPort process) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BOUND_SECONDS);
        while (process.exitCode().isEmpty() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
        assertTrue(process.exitCode().isPresent(), "app did not exit within " + BOUND_SECONDS + " s");
    }

    private static String json(Object value) throws IOException {
        return new ObjectMapper().writeValueAsString(value);
    }
}
