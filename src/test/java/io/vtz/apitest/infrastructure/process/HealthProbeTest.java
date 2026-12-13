package io.vtz.apitest.infrastructure.process;

import com.sun.net.httpserver.HttpServer;
import io.vtz.apitest.domain.app.HealthCheck;
import io.vtz.apitest.testsupport.StubHttpApp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class HealthProbeTest {
    private final HealthProbe probe = new HealthProbe();
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        for (int status : new int[]{200, 204, 301, 302, 404, 499, 500, 503}) {
            server.createContext("/status/" + status, exchange -> {
                if (status == 302) {
                    exchange.getResponseHeaders().add("Location", "/status/500");
                }
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
            });
        }
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void httpStatusBelow500IsHealthyIncludingNotFoundAndUnfollowedRedirect() {
        for (int status : new int[]{200, 204, 301, 302, 404, 499}) {
            assertTrue(probe.isHealthy(http("/status/" + status)), "status " + status);
        }
        assertTrue(probe.isHealthy(http("/no-such-context")));
    }

    @Test
    void httpStatus500AndAboveIsNotHealthy() {
        assertFalse(probe.isHealthy(http("/status/500")));
        assertFalse(probe.isHealthy(http("/status/503")));
    }

    @Test
    void refusedHttpConnectionIsNotHealthy() throws IOException {
        URI closed = URI.create("http://127.0.0.1:" + StubHttpApp.freePort() + "/");

        assertFalse(probe.isHealthy(check(HealthCheck.Kind.HTTP, closed)));
    }

    @Test
    void tcpChecksOnlyThatSomethingListens() throws IOException {
        int port;
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = listening.getLocalPort();
            assertTrue(probe.isHealthy(check(HealthCheck.Kind.TCP, URI.create("http://127.0.0.1:" + port + "/missing"))));
        }
        assertFalse(probe.isHealthy(check(HealthCheck.Kind.TCP, URI.create("http://127.0.0.1:" + port + "/"))));
    }

    @Test
    void httpProbeDoesNotSpawnHttpClientThreads() throws IOException {
        HealthProbe fresh = new HealthProbe();
        assertTrue(fresh.isHealthy(http("/status/200")));
        assertTrue(fresh.isHealthy(http("/status/302")));
        assertTrue(fresh.isHealthy(http("/status/404")));
        assertFalse(fresh.isHealthy(http("/status/500")));
        URI closed = URI.create("http://127.0.0.1:" + StubHttpApp.freePort() + "/");
        assertFalse(fresh.isHealthy(check(HealthCheck.Kind.HTTP, closed)));

        boolean hasHttpClientThread = Thread.getAllStackTraces().keySet().stream()
                .map(Thread::getName)
                .anyMatch(name -> name.startsWith("HttpClient-"));
        assertFalse(hasHttpClientThread, "HealthProbe must not spawn java.net.http.HttpClient threads");
    }

    private HealthCheck http(String path) {
        return check(HealthCheck.Kind.HTTP, URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path));
    }

    private static HealthCheck check(HealthCheck.Kind kind, URI url) {
        return new HealthCheck(kind, url, Duration.ofSeconds(1), Duration.ofMillis(10));
    }
}
