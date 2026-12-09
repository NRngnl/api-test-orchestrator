package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.infrastructure.process.JvmShutdown;
import picocli.CommandLine;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

public final class ShutdownProbeMain {
    private ShutdownProbeMain() {
    }

    public static void main(String[] args) throws IOException {
        Path readyMarker = Path.of(args[0]);
        if (args[1].equals("hang")) {
            hangOnShutdown(readyMarker);
        }
        ApiTestOrchestratorCli cli = new ApiTestOrchestratorCli();
        cli.karateRunner = request -> {
            announceReady(readyMarker);
            blockForever();
            return null;
        };
        System.exit(new CommandLine(cli).execute(Arrays.copyOfRange(args, 2, args.length)));
    }

    private static void hangOnShutdown(Path readyMarker) throws IOException {
        new JvmShutdown(Duration.ofMillis(300)).register(ShutdownProbeMain::blockForever);
        announceReady(readyMarker);
        blockForever();
    }

    private static void announceReady(Path readyMarker) {
        try {
            Files.writeString(readyMarker, "ready");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void blockForever() {
        while (true) {
            LockSupport.park();
        }
    }
}
