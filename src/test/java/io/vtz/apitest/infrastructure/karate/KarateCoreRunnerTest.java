package io.vtz.apitest.infrastructure.karate;

import io.karatelabs.core.RunEventType;
import io.karatelabs.core.Runner;
import io.karatelabs.core.SuiteResult;
import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KarateCoreRunnerTest {
    @TempDir
    Path directory;

    @Test
    void doesNotBackupOutputDirAndReportsFailuresWithoutStepLogCapture() throws IOException {
        Path feature = Files.writeString(directory.resolve("sample.feature"), """
                Feature: runner check

                  Scenario: passes
                    * assert 1 == 1

                  Scenario: fails
                    * assert 1 == 2
                """);
        Path reports = directory.resolve("reports");
        Files.createDirectories(reports);
        Files.writeString(reports.resolve("marker.txt"), "existing");

        TestRunRequest request = new TestRunRequest(
                List.of(feature.toString()),
                List.of(),
                directory,
                directory,
                reports,
                1,
                false,
                false,
                false,
                false,
                "warn",
                Map.of());

        KarateCoreRunner runner = new KarateCoreRunner();
        TestRunResult result = runner.run(request);

        assertFalse(request.effectiveCaptureStepLogs());
        assertFalse(result.passed());
        assertEquals(2, result.scenarioCount());
        assertEquals(1, result.scenarioFailedCount());
        assertFalse(result.errors().isEmpty());
        try (Stream<Path> siblings = Files.list(directory)) {
            List<Path> backups = siblings
                    .filter(path -> path.getFileName().toString().startsWith("reports_"))
                    .toList();
            assertEquals(List.of(), backups);
        }
        assertTrue(Files.exists(reports.resolve("marker.txt")));
    }

    @Test
    void suppressesKarateConsoleSummaryWhenConsoleLevelIsOff() throws IOException {
        Path feature = Files.writeString(directory.resolve("quiet.feature"), """
                Feature: quiet run

                  Scenario: passes
                    * assert 2 + 2 == 4
                """);
        TestRunRequest request = new TestRunRequest(
                List.of(feature.toString()),
                List.of(),
                directory,
                directory,
                directory.resolve("quiet-reports"),
                1,
                false,
                false,
                false,
                false,
                "off",
                Map.of());

        PrintStream previousOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            TestRunResult result = new KarateCoreRunner().run(request);
            assertTrue(result.passed());
            assertEquals(1, result.scenarioCount());
        } finally {
            System.setOut(previousOut);
        }
        assertFalse(captured.toString(StandardCharsets.UTF_8).contains("Karate 2."));
    }

    @Test
    void cachesCallOnceAndSetupOnceWithinFeatureAndEvictsOnFeatureExit() throws IOException {
        Path callOnceCounter = directory.resolve("callonce-count.txt");
        Path setupOnceCounter = directory.resolve("setuponce-count.txt");
        Files.writeString(directory.resolve("callonce-counter.js"), counterScript(callOnceCounter));
        Files.writeString(directory.resolve("setuponce-counter.js"), counterScript(setupOnceCounter));
        Path feature = Files.writeString(directory.resolve("eviction.feature"), """
                Feature: cache eviction

                  Background:
                    * def onceData = callonce read('callonce-counter.js')

                  @setup
                  Scenario: setup once fixture
                    * def setupData = call read('setuponce-counter.js')

                  Scenario: first scenario populates caches
                    * def setupResult = karate.setupOnce()
                    * assert onceData.count == 1
                    * assert setupResult.setupData.count == 1

                  Scenario: second scenario reuses caches
                    * def setupResult = karate.setupOnce()
                    * assert onceData.count == 1
                    * assert setupResult.setupData.count == 1
                """);

        TestRunRequest request = new TestRunRequest(
                List.of(feature.toString()),
                List.of(),
                directory,
                directory,
                directory.resolve("eviction-reports"),
                1,
                false,
                false,
                false,
                false,
                "off",
                Map.of());

        Map<String, Map<String, Object>> callOnceCacheStore = new ConcurrentHashMap<>();
        Map<String, ReentrantLock> callOnceLockStore = new ConcurrentHashMap<>();
        Map<String, Map<String, Object>> setupOnceCacheStore = new ConcurrentHashMap<>();
        AtomicBoolean sawCallOnceEntry = new AtomicBoolean();
        AtomicBoolean sawCallOnceLock = new AtomicBoolean();
        AtomicBoolean sawSetupOnceEntry = new AtomicBoolean();

        SuiteResult result;
        try (PooledHttpClientFactory httpClientFactory = new PooledHttpClientFactory(1)) {
            Runner.Builder builder = KarateCoreRunner.configureBuilder(
                            request,
                            httpClientFactory,
                            callOnceCacheStore,
                            callOnceLockStore,
                            setupOnceCacheStore)
                    .listener(event -> {
                        if (event.getType() == RunEventType.SCENARIO_EXIT) {
                            if (!callOnceCacheStore.isEmpty()) {
                                sawCallOnceEntry.set(true);
                            }
                            if (!callOnceLockStore.isEmpty()) {
                                sawCallOnceLock.set(true);
                            }
                            if (!setupOnceCacheStore.isEmpty()) {
                                sawSetupOnceEntry.set(true);
                            }
                        }
                        return true;
                    });
            result = builder.parallel(1);
        }

        assertEquals(0, result.getScenarioFailedCount(), () -> "errors: " + result.getErrors());
        assertEquals(2, result.getScenarioCount());
        assertEquals("1", Files.readString(callOnceCounter).trim());
        assertEquals("1", Files.readString(setupOnceCounter).trim());
        assertTrue(sawCallOnceEntry.get());
        assertTrue(sawCallOnceLock.get());
        assertTrue(sawSetupOnceEntry.get());
        assertTrue(callOnceCacheStore.isEmpty());
        assertTrue(callOnceLockStore.isEmpty());
        assertTrue(setupOnceCacheStore.isEmpty());
    }

    @Test
    void sessionPersistsCallSingleCacheAndReusesHttpConnectionsAcrossFeatures() throws Exception {
        Path callSingleCounter = directory.resolve("callsingle-count.txt");
        Files.writeString(directory.resolve("single-counter.js"), counterScript(callSingleCounter));
        try (KeepAliveServer server = new KeepAliveServer()) {
            Path firstFeature = Files.writeString(directory.resolve("first.feature"), """
                    Feature: first session feature

                      Scenario: runs callSingle and first request
                        * def shared = karate.callSingle('single-counter.js')
                        * assert shared.count == 1
                        Given url 'http://127.0.0.1:%d/ping/1'
                        When method get
                        Then status 200
                        And match response.ok == true
                    """.formatted(server.port()));
            Path secondFeature = Files.writeString(directory.resolve("second.feature"), """
                    Feature: second session feature

                      Scenario: reuses callSingle and tcp connection
                        * def shared = karate.callSingle('single-counter.js')
                        * assert shared.count == 1
                        Given url 'http://127.0.0.1:%d/ping/2'
                        When method get
                        Then status 200
                        And match response.ok == true
                    """.formatted(server.port()));

            TestRunRequest baseRequest = new TestRunRequest(
                    List.of(directory.toString()),
                    List.of(),
                    directory,
                    directory,
                    directory.resolve("session-reports"),
                    1,
                    false,
                    false,
                    false,
                    false,
                    "off",
                    Map.of());

            try (KarateRunnerPort.Session session = new KarateCoreRunner().openSession(baseRequest)) {
                TestRunResult firstResult = session.runFeature(firstFeature.toString());
                TestRunResult secondResult = session.runFeature(secondFeature.toString());

                assertTrue(firstResult.passed(), () -> "first errors: " + firstResult.errors());
                assertTrue(secondResult.passed(), () -> "second errors: " + secondResult.errors());
            }

            assertEquals("1", Files.readString(callSingleCounter).trim());
            assertEquals(2, server.requestCount());
            assertEquals(1, server.connectionCount());
        }
    }

    private static String counterScript(Path counterFile) {
        String escaped = counterFile.toAbsolutePath().toString().replace("\\", "/");
        return """
                function fn() {
                  var Files = Java.type('java.nio.file.Files');
                  var Path = Java.type('java.nio.file.Path');
                  var p = Path.of('%s');
                  var next = Files.exists(p) ? parseInt(Files.readString(p).trim(), 10) + 1 : 1;
                  Files.writeString(p, '' + next);
                  return { count: next };
                }
                """.formatted(escaped);
    }

    private static final class KeepAliveServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
        private final Thread acceptor;
        private final AtomicInteger connections = new AtomicInteger();
        private final AtomicInteger requests = new AtomicInteger();

        private KeepAliveServer() throws IOException {
            this.serverSocket = new ServerSocket(0, 32, InetAddress.getLoopbackAddress());
            this.acceptor = Thread.ofVirtual().start(() -> {
                while (!serverSocket.isClosed()) {
                    try {
                        Socket socket = serverSocket.accept();
                        connections.incrementAndGet();
                        workers.submit(() -> serve(socket));
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        int connectionCount() {
            return connections.get();
        }

        int requestCount() {
            return requests.get();
        }

        @Override
        public void close() throws Exception {
            serverSocket.close();
            acceptor.join(2_000);
            workers.close();
        }

        private void serve(Socket socket) {
            try (socket) {
                socket.setTcpNoDelay(true);
                BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                byte[] response = ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                        + body.length + "\r\nConnection: keep-alive\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1);
                while (readRequestHead(in)) {
                    requests.incrementAndGet();
                    out.write(response);
                    out.write(body);
                    out.flush();
                }
            } catch (IOException ignored) {
            }
        }

        private static boolean readRequestHead(InputStream in) throws IOException {
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return false;
            }
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
            }
            return true;
        }

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            int b;
            boolean any = false;
            while ((b = in.read()) != -1) {
                any = true;
                if (b == '\n') {
                    break;
                }
                if (b != '\r') {
                    buffer.write(b);
                }
            }
            return any ? buffer.toString(StandardCharsets.ISO_8859_1) : null;
        }
    }
}
