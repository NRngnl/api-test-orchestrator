package io.vtz.apitest.infrastructure.karate;

import io.netty.handler.ssl.util.SelfSignedCertificate;
import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 2, unit = TimeUnit.MINUTES)
class KarateMockServerRegistrySslTest {
    private static final String FEATURE = Path.of("src/test/resources/mock/simple-mock.feature").toAbsolutePath().toString();

    @Test
    void selfSignedSslMocksServeHttpsReuseContextAndLeaveNoTempCertFiles() throws Exception {
        Set<Path> beforeTempFiles = keyutilTempFiles();
        int port = TestPorts.available();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try (HttpClient client = trustAllHttpsClient()) {
            RunningMockServer first = registry.start(sslSpec(port, null, null));
            assertTrue(first.ssl());
            assertEquals(200, httpsGet(client, port).statusCode());
            registry.stop(first.id());

            long startNanos = System.nanoTime();
            RunningMockServer second = registry.start(sslSpec(port, null, null));
            long secondStartMillis = (System.nanoTime() - startNanos) / 1_000_000L;
            assertEquals(200, httpsGet(client, port).statusCode());
            registry.stop(second.id());

            assertTrue(secondStartMillis < 200, "cached self-signed SSL start took " + secondStartMillis + "ms");
            assertEquals(beforeTempFiles, keyutilTempFiles());
        } finally {
            registry.stopAll();
            registry.closeReservations();
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void rapidFixedPortSslAndHttpRestartsNeverFailToBind() throws Exception {
        SelfSignedCertificate cert = new SelfSignedCertificate("localhost");
        int port = TestPorts.available();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try (HttpClient httpsClient = trustAllHttpsClient();
             HttpClient httpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            String certPath = cert.certificate().getAbsolutePath();
            String keyPath = cert.privateKey().getAbsolutePath();
            for (int cycle = 0; cycle < 30; cycle++) {
                boolean ssl = (cycle % 2) == 0;
                MockServerSpec spec = ssl
                        ? sslSpec(port, certPath, keyPath)
                        : new MockServerSpec(FEATURE, port, false, null, null, null, true, true, Map.of(), StopMode.FAST, false);
                RunningMockServer running = registry.start(spec);
                HttpResponse<String> response = ssl
                        ? httpsGet(httpsClient, port)
                        : httpClient.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode());
                assertEquals("close", response.headers().firstValue("Connection").orElseThrow());
                registry.stop(running.id());
            }
        } finally {
            registry.stopAll();
            registry.closeReservations();
            cert.delete();
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void rotatingPemFilesInPlaceRebindsWithNewCertificateOnSupersede(@TempDir Path tempDir) throws Exception {
        SelfSignedCertificate firstCert = new SelfSignedCertificate("first.localhost");
        SelfSignedCertificate secondCert = new SelfSignedCertificate("second.localhost");
        Path certFile = tempDir.resolve("mock.crt");
        Path keyFile = tempDir.resolve("mock.key");
        int port = TestPorts.available();
        KarateMockServerRegistry registry = new KarateMockServerRegistry();
        try (HttpClient client = trustAllHttpsClient()) {
            Files.copy(firstCert.certificate().toPath(), certFile, StandardCopyOption.REPLACE_EXISTING);
            Files.copy(firstCert.privateKey().toPath(), keyFile, StandardCopyOption.REPLACE_EXISTING);

            registry.start(sslSpec(port, certFile.toString(), keyFile.toString()));
            HttpResponse<String> firstResponse = httpsGet(client, port);
            X509Certificate firstPresented = (X509Certificate) firstResponse.sslSession().orElseThrow().getPeerCertificates()[0];

            Files.copy(secondCert.certificate().toPath(), certFile, StandardCopyOption.REPLACE_EXISTING);
            Files.copy(secondCert.privateKey().toPath(), keyFile, StandardCopyOption.REPLACE_EXISTING);
            FileTime bumped = FileTime.from(Instant.now().plusSeconds(10));
            Files.setLastModifiedTime(certFile, bumped);
            Files.setLastModifiedTime(keyFile, bumped);

            registry.start(sslSpec(port, certFile.toString(), keyFile.toString()));
            HttpResponse<String> secondResponse = httpsGet(client, port);
            X509Certificate secondPresented = (X509Certificate) secondResponse.sslSession().orElseThrow().getPeerCertificates()[0];

            assertNotEquals(firstPresented.getSerialNumber(), secondPresented.getSerialNumber());
            assertTrue(secondPresented.getSubjectX500Principal().getName().contains("second.localhost"));
        } finally {
            registry.stopAll();
            registry.closeReservations();
            firstCert.delete();
            secondCert.delete();
        }
    }

    private static MockServerSpec sslSpec(int port, String certPath, String keyPath) {
        return new MockServerSpec(FEATURE, port, true, certPath, keyPath, null, true, true, Map.of(), StopMode.FAST, false);
    }

    private static HttpResponse<String> httpsGet(HttpClient client, int port) throws IOException, InterruptedException {
        return client.send(
                HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpClient trustAllHttpsClient() throws Exception {
        TrustManager[] trustAll = new TrustManager[] {
                new X509ExtendedTrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
                    }

                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }
        };
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, trustAll, new SecureRandom());
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .sslContext(sslContext)
                .build();
    }

    private static Set<Path> keyutilTempFiles() throws IOException {
        Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
        try (Stream<Path> entries = Files.list(tmpDir)) {
            return entries
                    .filter(path -> path.getFileName().toString().startsWith("keyutil_"))
                    .collect(Collectors.toSet());
        }
    }
}
