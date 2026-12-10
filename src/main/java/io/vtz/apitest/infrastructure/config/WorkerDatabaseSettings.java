package io.vtz.apitest.infrastructure.config;

import java.util.ArrayList;
import java.util.List;

public final class WorkerDatabaseSettings {
    private WorkerDatabaseSettings() {
    }

    public static class Mysql {
        public String jdbcUrl;
        public String replicaJdbcUrl;
        public String username;
        public String password;
        public boolean replicaToPrimary = true;
    }

    public static class Source {
        public List<String> initSql = new ArrayList<>();
    }
}
