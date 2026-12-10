package io.vtz.apitest.infrastructure.config;

import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.db.LogicalDatabase;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

final class WorkerDatabaseFactory {
    private WorkerDatabaseFactory() {
    }

    static DatabaseNames names(FrameworkConfig config, Integer worker) {
        Map<String, WorkerDatabaseSettings.Source> databases = databases(config);
        return new DatabaseNames(new ArrayList<>(databases.keySet()), worker);
    }

    static List<LogicalDatabase> logicalDatabases(FrameworkConfig config) {
        List<LogicalDatabase> result = new ArrayList<>();
        databases(config).forEach((name, source) -> {
            if (source == null) {
                throw new IllegalArgumentException("databases." + name + " must not be empty");
            }
            List<Path> initSql = new ArrayList<>();
            for (String entry : source.initSql == null ? List.<String>of() : source.initSql) {
                if (entry == null || entry.isBlank()) {
                    throw new IllegalArgumentException("databases." + name + ".initSql entries must not be blank");
                }
                initSql.add(Path.of(entry));
            }
            result.add(new LogicalDatabase(name, initSql));
        });
        return List.copyOf(result);
    }

    static DatabaseTarget mysqlTarget(FrameworkConfig config) {
        WorkerDatabaseSettings.Mysql mysql = config.mysql;
        if (mysql == null || mysql.jdbcUrl == null || mysql.jdbcUrl.isBlank()) {
            return null;
        }
        return new DatabaseTarget(mysql.jdbcUrl, mysql.username, mysql.password);
    }

    static DatabaseTarget mysqlReplicaTarget(FrameworkConfig config) {
        WorkerDatabaseSettings.Mysql mysql = config.mysql;
        if (mysql == null || mysql.replicaJdbcUrl == null || mysql.replicaJdbcUrl.isBlank()) {
            return null;
        }
        return new DatabaseTarget(mysql.replicaJdbcUrl, mysql.username, mysql.password);
    }

    static boolean replicaToPrimary(FrameworkConfig config) {
        return config.mysql == null || config.mysql.replicaToPrimary;
    }

    static Map<String, String> childEnvironment(
            List<AppSpec> apps, DatabaseNames names, boolean replicaToPrimary, UnaryOperator<String> effective) {
        Map<String, String> overlay = new LinkedHashMap<>(sharedDatabaseEnv(apps, names));
        if (replicaToPrimary) {
            primaryByReplica(apps).forEach((replicaKey, primaryKey) -> {
                String value = overlay.containsKey(primaryKey) ? overlay.get(primaryKey) : effective.apply(primaryKey);
                if (value != null) {
                    overlay.put(replicaKey, value);
                }
            });
        }
        return overlay;
    }

    static Map<String, String> sharedDatabaseEnv(List<AppSpec> apps, DatabaseNames names) {
        Map<String, Set<String>> physicalByKey = new LinkedHashMap<>();
        Map<String, String> renamed = new LinkedHashMap<>();
        for (AppSpec app : apps) {
            app.dbEnv().forEach((key, logical) -> {
                String physical = names.physical(logical);
                physicalByKey.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(physical);
                if (!physical.equals(logical)) {
                    renamed.put(key, physical);
                }
            });
        }
        renamed.keySet().forEach(key -> {
            if (physicalByKey.get(key).size() > 1) {
                throw new IllegalArgumentException("dbEnv key " + key + " maps to different databases "
                        + physicalByKey.get(key) + " in different apps");
            }
        });
        return renamed;
    }

    private static Map<String, String> primaryByReplica(List<AppSpec> apps) {
        Map<String, String> merged = new LinkedHashMap<>();
        for (AppSpec app : apps) {
            app.replicaEnv().forEach((replicaKey, primaryKey) -> {
                String previous = merged.putIfAbsent(replicaKey, primaryKey);
                if (previous != null && !previous.equals(primaryKey)) {
                    throw new IllegalArgumentException("replicaEnv key " + replicaKey + " copies both " + previous
                            + " and " + primaryKey + " in different apps");
                }
            });
        }
        return merged;
    }

    private static Map<String, WorkerDatabaseSettings.Source> databases(FrameworkConfig config) {
        return config.databases == null ? Map.of() : config.databases;
    }
}
