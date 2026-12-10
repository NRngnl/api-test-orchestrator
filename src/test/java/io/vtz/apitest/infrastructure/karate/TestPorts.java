package io.vtz.apitest.infrastructure.karate;

import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;

final class TestPorts {
    private static final String TIME_WAIT_STATE = "06";

    private TestPorts() {
    }

    static int available() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    static boolean canBindWithoutReuse(int port) throws IOException {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(port));
            return true;
        } catch (BindException e) {
            return false;
        }
    }

    static OptionalInt timeWaitSocketsInvolving(int port) throws IOException {
        int count = 0;
        String suffix = String.format(":%04X", port);
        for (String table : List.of("/proc/net/tcp", "/proc/net/tcp6")) {
            Path path = Path.of(table);
            if (!Files.isReadable(path)) {
                return OptionalInt.empty();
            }
            for (String line : Files.readAllLines(path).stream().skip(1).toList()) {
                String[] columns = line.trim().split("\\s+");
                if (columns[3].equals(TIME_WAIT_STATE) && (columns[1].endsWith(suffix) || columns[2].endsWith(suffix))) {
                    count++;
                }
            }
        }
        return OptionalInt.of(count);
    }
}
