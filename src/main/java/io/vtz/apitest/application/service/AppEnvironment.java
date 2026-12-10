package io.vtz.apitest.application.service;

import io.vtz.apitest.domain.app.AppSpec;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

public final class AppEnvironment {
    private final DotenvParser dotenv;
    private final Map<String, String> inherited;
    private final UnaryOperator<String> physicalDatabaseName;
    private final boolean replicaToPrimary;

    public AppEnvironment(
            DotenvParser dotenv,
            Map<String, String> inherited,
            UnaryOperator<String> physicalDatabaseName,
            boolean replicaToPrimary) {
        this.dotenv = dotenv;
        this.inherited = Map.copyOf(inherited);
        this.physicalDatabaseName = physicalDatabaseName;
        this.replicaToPrimary = replicaToPrimary;
    }

    public Map<String, String> resolve(AppSpec app) {
        Map<String, String> environment = new LinkedHashMap<>(inherited);
        if (app.envFile() != null) {
            environment.putAll(dotenv.parse(app.envFile()));
        }
        environment.putAll(app.environment());
        app.dbEnv().forEach((key, logicalName) -> environment.put(key, physicalDatabaseName.apply(logicalName)));
        if (replicaToPrimary) {
            app.replicaEnv().forEach((replicaKey, primaryKey) -> {
                String value = environment.get(primaryKey);
                if (value == null) {
                    throw new IllegalStateException(
                            "App " + app.name() + ": replicaEnv " + replicaKey + " copies " + primaryKey + ", which is not set");
                }
                environment.put(replicaKey, value);
            });
        }
        return environment;
    }
}
