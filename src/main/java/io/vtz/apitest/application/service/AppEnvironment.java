package io.vtz.apitest.application.service;

import io.vtz.apitest.domain.app.AppSpec;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

public final class AppEnvironment {
    private final DotenvParser dotenv;
    private final Map<String, String> inherited;
    private final UnaryOperator<String> physicalDatabaseName;

    public AppEnvironment(DotenvParser dotenv, Map<String, String> inherited, UnaryOperator<String> physicalDatabaseName) {
        this.dotenv = dotenv;
        this.inherited = Map.copyOf(inherited);
        this.physicalDatabaseName = physicalDatabaseName;
    }

    public Map<String, String> resolve(AppSpec app) {
        Map<String, String> environment = new LinkedHashMap<>(inherited);
        if (app.envFile() != null) {
            environment.putAll(dotenv.parse(app.envFile()));
        }
        environment.putAll(app.environment());
        app.dbEnv().forEach((key, logicalName) -> environment.put(key, physicalDatabaseName.apply(logicalName)));
        return environment;
    }
}
