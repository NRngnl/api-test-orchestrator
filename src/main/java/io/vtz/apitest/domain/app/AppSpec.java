package io.vtz.apitest.domain.app;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

public record AppSpec(
        String name,
        List<String> command,
        Path workingDir,
        Path envFile,
        Map<String, String> environment,
        Map<String, String> dbEnv,
        Map<String, String> replicaEnv,
        URI baseUrl,
        HealthCheck health,
        Duration stopGrace,
        List<String> dependsOn
) {
    public static final Duration DEFAULT_STOP_GRACE = Duration.ofSeconds(5);

    public AppSpec {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("app name is required");
        }
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("command is required");
        }
        if (baseUrl == null || health == null) {
            throw new IllegalArgumentException("baseUrl and health are required");
        }
        command = List.copyOf(command);
        environment = Map.copyOf(environment == null ? Map.of() : environment);
        dbEnv = Map.copyOf(dbEnv == null ? Map.of() : dbEnv);
        replicaEnv = Map.copyOf(replicaEnv == null ? Map.of() : replicaEnv);
        stopGrace = stopGrace == null ? DEFAULT_STOP_GRACE : stopGrace;
        if (stopGrace.isNegative()) {
            throw new IllegalArgumentException("stopGrace must not be negative");
        }
        dependsOn = List.copyOf(dependsOn == null ? List.of() : dependsOn);
    }
}
