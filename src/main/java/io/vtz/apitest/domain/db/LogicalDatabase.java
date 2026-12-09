package io.vtz.apitest.domain.db;

import java.nio.file.Path;
import java.util.List;

public record LogicalDatabase(String name, List<Path> initSql) {
    public LogicalDatabase {
        DatabaseNames.requireLogicalName(name);
        if (initSql == null || initSql.isEmpty()) {
            throw new IllegalArgumentException("databases." + name + ".initSql must list at least one file or directory");
        }
        initSql = List.copyOf(initSql);
    }
}
