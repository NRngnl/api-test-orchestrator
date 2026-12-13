package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.application.port.HealthProbePort;
import io.vtz.apitest.domain.app.HealthCheck;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;

public class HealthProbe implements HealthProbePort {
    private static final int HTTP_TIMEOUT_MILLIS = 2_000;
    private static final int TCP_CONNECT_TIMEOUT_MILLIS = 500;
    private static final int FIRST_UNHEALTHY_STATUS = 500;

    @Override
    public boolean isHealthy(HealthCheck check) {
        return switch (check.kind()) {
            case TCP -> canConnect(check.url());
            case HTTP -> answersBelow500(check.url());
        };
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

    private static boolean answersBelow500(URI url) {
        HttpURLConnection connection = null;
        int status = -1;
        try {
            if (!(url.toURL().openConnection() instanceof HttpURLConnection http)) {
                return false;
            }
            connection = http;
            connection.setConnectTimeout(HTTP_TIMEOUT_MILLIS);
            connection.setReadTimeout(HTTP_TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            status = connection.getResponseCode();
            return status >= 0 && status < FIRST_UNHEALTHY_STATUS;
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            if (connection != null) {
                closeStreams(connection, status);
                connection.disconnect();
            }
        }
    }

    private static void closeStreams(HttpURLConnection connection, int status) {
        if (status >= 0 && status < 400) {
            try {
                closeQuietly(connection.getInputStream());
            } catch (IOException ignored) {
            }
        }
        closeQuietly(connection.getErrorStream());
    }

    private static void closeQuietly(InputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
            }
        }
    }
}
