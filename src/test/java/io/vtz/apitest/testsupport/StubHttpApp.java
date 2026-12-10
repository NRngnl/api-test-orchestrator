package io.vtz.apitest.testsupport;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;

public final class StubHttpApp {
    private StubHttpApp() {
    }

    public static String javaBinary() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    public static List<String> serve(int port, Path directory) {
        return List.of(javaBinary(), "-m", "jdk.httpserver", "-b", "127.0.0.1",
                "-p", String.valueOf(port), "-d", directory.toAbsolutePath().toString());
    }

    public static List<String> shellThenServe(String script, int port, Path directory) {
        return List.of("/bin/sh", "-c", script + "; exec \"$0\" \"$@\"", javaBinary(), "-m", "jdk.httpserver", "-b", "127.0.0.1",
                "-p", String.valueOf(port), "-d", directory.toAbsolutePath().toString());
    }

    public static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
