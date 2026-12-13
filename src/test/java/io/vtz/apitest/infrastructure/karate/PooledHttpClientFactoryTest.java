package io.vtz.apitest.infrastructure.karate;

import io.karatelabs.core.KarateConfig;
import io.karatelabs.http.HttpClient;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpResponse;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocketFactory;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PooledHttpClientFactoryTest {
    @TempDir
    Path directory;

    @Test
    void defersPoolAndSystemTlsInitializationUntilFirstMatchingRequest() throws Exception {
        Path keyStorePath = generateSelfSignedPkcs12(directory.resolve("lazy-tls-server.p12"));
        assertDoesNotThrow(() -> {
            try (PooledHttpClientFactory unused = new PooledHttpClientFactory(1)) {
                assertFalse(unused.isDefaultPoolInitialized());
                assertFalse(unused.isTrustAllPoolInitialized());
                assertFalse(unused.isDefaultTlsInitialized());
            }
        });

        try (KeepAliveTestServer httpServer = KeepAliveTestServer.startHttp();
             KeepAliveTestServer httpsServer = KeepAliveTestServer.startHttps(keyStorePath);
             PooledHttpClientFactory factory = new PooledHttpClientFactory(2)) {
            assertFalse(factory.isDefaultPoolInitialized());
            assertFalse(factory.isTrustAllPoolInitialized());
            assertFalse(factory.isDefaultTlsInitialized());

            HttpClient plainClient = factory.create();
            HttpRequest httpRequest = new HttpRequest();
            httpRequest.setMethod("GET");
            httpRequest.setUrl("http://127.0.0.1:" + httpServer.port() + "/ok/plain");
            HttpResponse httpResponse = plainClient.invoke(httpRequest);
            factory.release(plainClient);

            assertEquals(200, httpResponse.getStatus());
            assertTrue(factory.isDefaultPoolInitialized());
            assertFalse(factory.isDefaultTlsInitialized());
            assertFalse(factory.isTrustAllPoolInitialized());

            HttpClient trustAllClient = factory.create();
            KarateConfig trustAllConfig = new KarateConfig();
            trustAllConfig.configure("ssl", true);
            trustAllClient.apply(trustAllConfig);
            HttpRequest trustAllRequest = new HttpRequest();
            trustAllRequest.setMethod("GET");
            trustAllRequest.setUrl("https://127.0.0.1:" + httpsServer.port() + "/ok/trust-all");
            HttpResponse trustAllResponse = trustAllClient.invoke(trustAllRequest);
            factory.release(trustAllClient);

            assertEquals(200, trustAllResponse.getStatus());
            assertTrue(factory.isTrustAllPoolInitialized());
            assertFalse(factory.isDefaultTlsInitialized());

            HttpClient defaultHttpsClient = factory.create();
            HttpRequest defaultHttpsRequest = new HttpRequest();
            defaultHttpsRequest.setMethod("GET");
            defaultHttpsRequest.setUrl("https://127.0.0.1:" + httpsServer.port() + "/ok/default-tls");
            assertThrows(RuntimeException.class, () -> defaultHttpsClient.invoke(defaultHttpsRequest));
            factory.release(defaultHttpsClient);

            assertTrue(factory.isDefaultTlsInitialized());
        }
    }

    @Test
    void reusesKeepAliveTcpConnectionsAcrossScenariosInOneSuite() throws Exception {
        try (KeepAliveTestServer server = KeepAliveTestServer.startHttp()) {
            StringBuilder feature = new StringBuilder("Feature: keep-alive reuse\n\n");
            for (int i = 0; i < 6; i++) {
                feature.append("  Scenario: call-").append(i).append("\n")
                        .append("    Given url 'http://127.0.0.1:").append(server.port()).append("/ok/").append(i).append("'\n")
                        .append("    When method get\n")
                        .append("    Then status 200\n")
                        .append("    And match response.ok == true\n")
                        .append("    Given url 'http://127.0.0.1:").append(server.port()).append("/ok/second/").append(i).append("'\n")
                        .append("    When method get\n")
                        .append("    Then status 200\n\n");
            }
            Path featureFile = Files.writeString(directory.resolve("reuse.feature"), feature.toString());

            TestRunResult result = new KarateCoreRunner().run(request(featureFile, 1));

            assertTrue(result.passed(), () -> "errors: " + result.errors());
            assertEquals(6, result.scenarioCount());
            assertEquals(12, server.requestCount());
            assertEquals(1, server.connectionCount());
        }
    }

    @Test
    void isolatesCookiesAcrossScenariosWhenSharingConnectionPool() throws Exception {
        try (KeepAliveTestServer server = KeepAliveTestServer.startHttp()) {
            Path featureFile = Files.writeString(directory.resolve("cookies.feature"), """
                    Feature: cookie isolation

                      Scenario: first scenario sets cookies via redirect and direct response
                        Given url 'http://127.0.0.1:%d/redirect-cookie'
                        When method get
                        Then status 200
                        And match response.cookie contains 'hop=beta'
                        And match responseCookies.hop.value == 'beta'
                        Given url 'http://127.0.0.1:%d/set-cookie'
                        When method get
                        Then status 200
                        Given url 'http://127.0.0.1:%d/echo-cookie'
                        When method get
                        Then status 200
                        And match response.cookie contains 'session=alpha'
                        And match response.cookie contains 'hop=beta'

                      Scenario: second scenario receives no cookies from first scenario
                        Given url 'http://127.0.0.1:%d/echo-cookie'
                        When method get
                        Then status 200
                        And match response.cookie == ''
                    """.formatted(server.port(), server.port(), server.port(), server.port()));

            TestRunResult result = new KarateCoreRunner().run(request(featureFile, 1));

            assertTrue(result.passed(), () -> "errors: " + result.errors());
            assertEquals(2, result.scenarioCount());
            assertEquals(1, server.connectionCount());
        }
    }

    @Test
    void isolatesCookiesAcrossParallelScenariosSharingConnectionPool() throws Exception {
        try (KeepAliveTestServer server = KeepAliveTestServer.startHttp()) {
            StringBuilder feature = new StringBuilder("Feature: parallel cookie isolation\n\n");
            for (int i = 0; i < 8; i++) {
                feature.append("  Scenario: worker-").append(i).append("\n")
                        .append("    Given url 'http://127.0.0.1:").append(server.port()).append("/set-cookie/u").append(i).append("'\n")
                        .append("    When method get\n")
                        .append("    Then status 200\n")
                        .append("    Given url 'http://127.0.0.1:").append(server.port()).append("/echo-cookie'\n")
                        .append("    When method get\n")
                        .append("    Then status 200\n")
                        .append("    And match response.cookie == 'user=u").append(i).append("'\n\n");
            }
            Path featureFile = Files.writeString(directory.resolve("parallel-cookies.feature"), feature.toString());

            TestRunResult result = new KarateCoreRunner().run(request(featureFile, 4));

            assertTrue(result.passed(), () -> "errors: " + result.errors());
            assertEquals(8, result.scenarioCount());
            assertTrue(server.connectionCount() <= 4, "expected <= 4 TCP connections, got " + server.connectionCount());
        }
    }

    @Test
    void supportsSslTrustAllWithTlsReuseAndCustomTrustStoreFallback() throws Exception {
        Path keyStorePath = generateSelfSignedPkcs12(directory.resolve("test-server.p12"));
        try (KeepAliveTestServer server = KeepAliveTestServer.startHttps(keyStorePath)) {
            Path featureFile = Files.writeString(directory.resolve("ssl.feature"), """
                    Feature: tls reuse and custom trust store

                      Scenario: ssl trust-all 1
                        * configure ssl = true
                        Given url 'https://127.0.0.1:%d/ok/1'
                        When method get
                        Then status 200
                        And match response.ok == true

                      Scenario: ssl trust-all 2
                        * configure ssl = true
                        Given url 'https://127.0.0.1:%d/ok/2'
                        When method get
                        Then status 200
                        And match response.ok == true

                      Scenario: ssl trust-all 3
                        * configure ssl = true
                        Given url 'https://127.0.0.1:%d/ok/3'
                        When method get
                        Then status 200
                        And match response.ok == true

                      Scenario: ssl custom trustStore fallback
                        * configure ssl = { trustAll: false, trustStore: '%s', trustStorePassword: 'changeit', trustStoreType: 'PKCS12' }
                        Given url 'https://127.0.0.1:%d/ok/4'
                        When method get
                        Then status 200
                        And match response.ok == true
                    """.formatted(
                    server.port(),
                    server.port(),
                    server.port(),
                    keyStorePath.toAbsolutePath().toString().replace("\\", "/"),
                    server.port()));

            TestRunResult result = new KarateCoreRunner().run(request(featureFile, 1));

            assertTrue(result.passed(), () -> "errors: " + result.errors());
            assertEquals(4, result.scenarioCount());
            assertEquals(4, server.requestCount());
            assertEquals(2, server.connectionCount());
        }
    }

    @Test
    void rejectsUntrustedHttpsWhenSslTrustAllIsNotConfigured() throws Exception {
        Path keyStorePath = generateSelfSignedPkcs12(directory.resolve("untrusted-server.p12"));
        try (KeepAliveTestServer server = KeepAliveTestServer.startHttps(keyStorePath)) {
            Path featureFile = Files.writeString(directory.resolve("untrusted-ssl.feature"), """
                    Feature: default tls verification

                      Scenario: fails against self-signed cert when ssl is not enabled
                        Given url 'https://127.0.0.1:%d/ok/1'
                        When method get
                        Then status 200
                    """.formatted(server.port()));

            TestRunResult result = new KarateCoreRunner().run(request(featureFile, 1));

            assertFalse(result.passed());
            assertEquals(1, result.scenarioFailedCount());
        }
    }

    @Test
    void isolatesPerScenarioReadTimeoutAndFollowRedirectsOverrides() throws Exception {
        try (KeepAliveTestServer server = KeepAliveTestServer.startHttp()) {
            Path featureFile = Files.writeString(directory.resolve("overrides.feature"), """
                    Feature: per-scenario overrides

                      Scenario: short readTimeout fails on slow response
                        * configure readTimeout = 120
                        Given url 'http://127.0.0.1:%d/slow-600'
                        When method get
                        Then status 200

                      Scenario: next scenario restores default readTimeout
                        Given url 'http://127.0.0.1:%d/slow-250'
                        When method get
                        Then status 200
                        And match response.ok == true

                      Scenario: disabled followRedirects returns 302
                        * configure followRedirects = false
                        Given url 'http://127.0.0.1:%d/redirect'
                        When method get
                        Then status 302

                      Scenario: next scenario follows redirects by default
                        Given url 'http://127.0.0.1:%d/redirect'
                        When method get
                        Then status 200
                        And match response.ok == true
                    """.formatted(server.port(), server.port(), server.port(), server.port()));

            TestRunResult result = new KarateCoreRunner().run(request(featureFile, 1));

            assertFalse(result.passed());
            assertEquals(4, result.scenarioCount());
            assertEquals(1, result.scenarioFailedCount());
            assertTrue(
                    result.errors().stream().anyMatch(e -> e.toLowerCase(Locale.ROOT).contains("timed out")),
                    () -> "unexpected errors: " + result.errors());
        }
    }

    @Test
    void decompressesGzipResponsesAndAppliesConfiguredCharsetAndHeaders() throws Exception {
        try (KeepAliveTestServer server = KeepAliveTestServer.startHttp()) {
            Path featureFile = Files.writeString(directory.resolve("headers-gzip.feature"), """
                    Feature: gzip and charset

                      Scenario: gzip response and custom request header
                        * configure headers = { 'X-Trace-Id': 'trace-99' }
                        Given url 'http://127.0.0.1:%d/gzip'
                        When method get
                        Then status 200
                        And match response == { compressed: true, trace: 'trace-99' }
                        And match responseHeaders['Content-Encoding'] == null

                      Scenario: configured charset applied to content type without charset
                        * configure charset = 'ISO-8859-1'
                        Given url 'http://127.0.0.1:%d/echo-content-type'
                        And header Content-Type = 'text/plain'
                        And request 'hello'
                        When method post
                        Then status 200
                        And match response.contentType contains 'ISO-8859-1'
                    """.formatted(server.port(), server.port()));

            TestRunResult result = new KarateCoreRunner().run(request(featureFile, 1));

            assertTrue(result.passed(), () -> "errors: " + result.errors());
            assertEquals(2, result.scenarioCount());
        }
    }

    private TestRunRequest request(Path featureFile, int threads) {
        return new TestRunRequest(
                List.of(featureFile.toString()),
                List.of(),
                directory,
                directory,
                directory.resolve("reports"),
                threads,
                false,
                false,
                false,
                false,
                "off",
                Map.of());
    }

    private static Path generateSelfSignedPkcs12(Path target) throws Exception {
        Process process = new ProcessBuilder(
                "keytool",
                "-genkeypair",
                "-alias", "test",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-dname", "CN=127.0.0.1",
                "-ext", "SAN=IP:127.0.0.1,DNS:localhost",
                "-keystore", target.toAbsolutePath().toString(),
                "-storetype", "PKCS12",
                "-storepass", "changeit",
                "-keypass", "changeit",
                "-validity", "1")
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = process.waitFor();
        if (code != 0) {
            throw new IllegalStateException("keytool failed (" + code + "): " + output);
        }
        return target;
    }

    private static final class KeepAliveTestServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final ExecutorService workers;
        private final Thread acceptor;
        private final AtomicInteger connections = new AtomicInteger();
        private final AtomicInteger requests = new AtomicInteger();

        private KeepAliveTestServer(ServerSocket serverSocket) {
            this.serverSocket = serverSocket;
            this.workers = Executors.newVirtualThreadPerTaskExecutor();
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

        static KeepAliveTestServer startHttp() throws IOException {
            return new KeepAliveTestServer(new ServerSocket(0, 128, InetAddress.getLoopbackAddress()));
        }

        static KeepAliveTestServer startHttps(Path pkcs12Path) throws Exception {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(pkcs12Path)) {
                keyStore.load(in, "changeit".toCharArray());
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, "changeit".toCharArray());
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(kmf.getKeyManagers(), null, null);
            SSLServerSocketFactory factory = sslContext.getServerSocketFactory();
            ServerSocket socket = factory.createServerSocket(0, 128, InetAddress.getLoopbackAddress());
            return new KeepAliveTestServer(socket);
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
            acceptor.join(2000);
            workers.close();
        }

        private void serve(Socket socket) {
            try (socket) {
                socket.setTcpNoDelay(true);
                BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                while (true) {
                    ParsedRequest req = readRequest(in);
                    if (req == null) {
                        break;
                    }
                    requests.incrementAndGet();
                    writeResponse(req, out);
                    out.flush();
                }
            } catch (IOException | InterruptedException ignored) {
            }
        }

        private static ParsedRequest readRequest(BufferedInputStream in) throws IOException {
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return null;
            }
            String[] parts = requestLine.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";
            Map<String, String> headers = new LinkedHashMap<>();
            int contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String value = line.substring(colon + 1).trim();
                    headers.merge(name, value, (a, b) -> a + "; " + b);
                    if ("content-length".equals(name)) {
                        contentLength = Integer.parseInt(value);
                    }
                }
            }
            if (contentLength > 0) {
                byte[] ignoredBody = in.readNBytes(contentLength);
                if (ignoredBody.length < contentLength) {
                    return null;
                }
            }
            return new ParsedRequest(path, headers);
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

        private static void writeResponse(ParsedRequest req, OutputStream out) throws IOException, InterruptedException {
            String path = req.path();
            if ("/set-cookie".equals(path)) {
                byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                writeRaw(out, "200 OK", "application/json",
                        "Set-Cookie: session=alpha; Path=/\r\n", body);
                return;
            }
            if (path.startsWith("/set-cookie/")) {
                String value = path.substring("/set-cookie/".length());
                byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                writeRaw(out, "200 OK", "application/json",
                        "Set-Cookie: user=" + value + "; Path=/\r\n", body);
                return;
            }
            if ("/redirect-cookie".equals(path)) {
                writeRaw(out, "302 Found", "text/plain",
                        "Location: /echo-cookie\r\nSet-Cookie: hop=beta; Path=/\r\n", new byte[0]);
                return;
            }
            if ("/echo-cookie".equals(path)) {
                String cookie = req.headers().getOrDefault("cookie", "");
                byte[] body = ("{\"cookie\":\"" + cookie.replace("\"", "\\\"") + "\"}").getBytes(StandardCharsets.UTF_8);
                writeRaw(out, "200 OK", "application/json", "", body);
                return;
            }
            if ("/redirect".equals(path)) {
                writeRaw(out, "302 Found", "text/plain", "Location: /ok/redirected\r\n", new byte[0]);
                return;
            }
            if ("/slow-600".equals(path)) {
                Thread.sleep(600);
                writeRaw(out, "200 OK", "application/json", "", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if ("/slow-250".equals(path)) {
                Thread.sleep(250);
                writeRaw(out, "200 OK", "application/json", "", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if ("/gzip".equals(path)) {
                String trace = req.headers().getOrDefault("x-trace-id", "");
                String json = "{\"compressed\":true,\"trace\":\"" + trace + "\"}";
                ByteArrayOutputStream compressed = new ByteArrayOutputStream();
                try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
                    gzip.write(json.getBytes(StandardCharsets.UTF_8));
                }
                writeRaw(out, "200 OK", "application/json", "Content-Encoding: gzip\r\n", compressed.toByteArray());
                return;
            }
            if ("/echo-content-type".equals(path)) {
                String ct = req.headers().getOrDefault("content-type", "");
                byte[] body = ("{\"contentType\":\"" + ct.replace("\"", "\\\"") + "\"}").getBytes(StandardCharsets.UTF_8);
                writeRaw(out, "200 OK", "application/json", "", body);
                return;
            }
            writeRaw(out, "200 OK", "application/json", "", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
        }

        private static void writeRaw(
                OutputStream out, String status, String contentType, String extraHeaders, byte[] body) throws IOException {
            String header = "HTTP/1.1 " + status + "\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: keep-alive\r\n"
                    + extraHeaders
                    + "\r\n";
            out.write(header.getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
        }

        private record ParsedRequest(String path, Map<String, String> headers) {
        }
    }
}
