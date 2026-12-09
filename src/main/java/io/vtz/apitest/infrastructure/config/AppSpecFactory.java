package io.vtz.apitest.infrastructure.config;

import io.vtz.apitest.domain.app.AppGraph;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.app.HealthCheck;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class AppSpecFactory {
    private static final String LEGACY_APP_NAME = "api";

    private AppSpecFactory() {
    }

    static List<AppSpec> create(FrameworkConfig config) {
        List<AppSpec> specs = new ArrayList<>();
        Map<String, FrameworkConfig.App> apps = config.apps == null ? Map.of() : config.apps;
        if (config.api != null && config.api.command != null && !config.api.command.isEmpty()) {
            if (apps.containsKey(LEGACY_APP_NAME)) {
                throw new IllegalArgumentException(
                        "Config defines both 'api' and 'apps.api'. Keep one of them, or rename the entry under 'apps'");
            }
            specs.add(legacyApi(config.api));
        }
        apps.forEach((name, app) -> specs.add(app(name, app)));
        AppGraph.startOrder(specs);
        return List.copyOf(specs);
    }

    private static AppSpec legacyApi(FrameworkConfig.Api api) {
        URI healthUrl = URI.create(api.healthUrl);
        return new AppSpec(
                LEGACY_APP_NAME,
                api.command,
                path(api.workingDir),
                null,
                api.environment,
                api.dbEnv,
                api.replicaEnv,
                URI.create(healthUrl.getScheme() + "://" + healthUrl.getAuthority()),
                new HealthCheck(HealthCheck.Kind.TCP, healthUrl,
                        Duration.ofSeconds(api.healthTimeoutSeconds), Duration.ofMillis(api.healthIntervalMillis)),
                Duration.ofSeconds(api.stopGraceSeconds),
                List.of());
    }

    private static AppSpec app(String name, FrameworkConfig.App app) {
        if (app == null) {
            throw new IllegalArgumentException("apps." + name + " must not be empty");
        }
        try {
            URI baseUrl = baseUrl(app.baseUrl);
            return new AppSpec(
                    name,
                    app.command,
                    path(app.workingDir),
                    path(app.envFile),
                    app.environment,
                    app.dbEnv,
                    app.replicaEnv,
                    baseUrl,
                    new HealthCheck(HealthCheck.Kind.HTTP, healthUrl(baseUrl, app.healthPath),
                            Duration.ofSeconds(app.healthTimeout), Duration.ofMillis(app.healthIntervalMillis)),
                    Duration.ofSeconds(app.stopGraceSeconds),
                    app.dependsOn);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("apps." + name + ": " + e.getMessage(), e);
        }
    }

    private static URI baseUrl(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("baseUrl is required");
        }
        URI uri = URI.create(value);
        if (uri.getScheme() == null || uri.getHost() == null) {
            throw new IllegalArgumentException("baseUrl must be an absolute URL with a host: " + value);
        }
        return uri;
    }

    private static URI healthUrl(URI baseUrl, String healthPath) {
        String base = baseUrl.toString().replaceAll("/+$", "");
        String path = healthPath == null || healthPath.isBlank() ? "/" : healthPath;
        return URI.create(base + (path.startsWith("/") ? path : "/" + path));
    }

    private static Path path(String value) {
        return value == null || value.isBlank() ? null : Path.of(value);
    }
}
