package io.vtz.apitest.application.port;

import io.vtz.apitest.domain.db.InsertResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public interface DatabasePort extends AutoCloseable {
    InsertResult insertSafe(String table, Map<String, Object> row, List<String> ignoreKeys);

    default List<InsertResult> insertRows(String table, List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<InsertResult> results = new ArrayList<>(rows.size());
        for (int i = 0, size = rows.size(); i < size; i++) {
            results.add(insertSafe(table, rows.get(i), List.of()));
        }
        return results;
    }

    int execute(String sql, List<Object> params);

    List<Map<String, Object>> query(String sql, List<Object> params);

    void truncateTable(String table);

    default void truncateTables(List<String> tables) {
        if (tables == null || tables.isEmpty()) {
            return;
        }
        for (int i = 0, size = tables.size(); i < size; i++) {
            truncateTable(tables.get(i));
        }
    }

    @Override
    void close();
}
