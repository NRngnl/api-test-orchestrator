package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.application.port.HealthProbePort;
import io.vtz.apitest.domain.app.HealthCheck;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public class HealthProbe implements HealthProbePort {
    private static final Duration ATTEMPT_TIMEOUT = Duration.ofSeconds(2);
    private static final int TCP_CONNECT_TIMEOUT_MILLIS = 500;
    private static final int FIRST_UNHEALTHY_STATUS = 500;

    private volatile HttpClient client;

    @Override
    public boolean isHealthy(HealthCheck check) {
        return switch (check.kind()) {
            case TCP -> canConnect(check.url());
            case HTTP -> answersBelow500(check.url());
        };
    }

    boolean hasHttpClient() {
        return client != null;
    }

    private HttpClient httpClient() {
        HttpClient existing = client;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (client == null) {
                client = HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(ATTEMPT_TIMEOUT)
                        .build();
            }
            return client;
        }
    }

    static boolean canConnect(URI url) {
        int port = url.getPort() == -1 ? 80 : url.getPort();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(url.getHost(), port), TCP_CONNECT_TIMEOUT_MILLIS);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private boolean answersBelow500(URI url) {
        HttpRequest request = HttpRequest.newBuilder(url).timeout(ATTEMPT_TIMEOUT).GET().build();
        try {
            return httpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode() < FIRST_UNHEALTHY_STATUS;
        } catch (IOException | RuntimeException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
