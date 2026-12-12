package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.application.port.DatabasePort;
import io.vtz.apitest.application.service.FixtureRowPreparer;
import io.vtz.apitest.application.service.IdentifierFactory;
import io.vtz.apitest.domain.db.FixturePolicy;
import io.vtz.apitest.domain.db.InsertResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class DatabaseFacade implements AutoCloseable {
    private final DatabasePort database;
    private final FixtureRowPreparer fixtureRowPreparer;

    public DatabaseFacade(DatabasePort database) {
        this(database, new FixtureRowPreparer(FixturePolicy.none(), new IdentifierFactory()::randomString));
    }

    public DatabaseFacade(DatabasePort database, FixtureRowPreparer fixtureRowPreparer) {
        this.database = database;
        this.fixtureRowPreparer = fixtureRowPreparer;
    }

    public Map<String, Object> insertSafe(String table, Map<String, Object> row) {
        return insertSafe(table, row, List.of());
    }

    public Map<String, Object> insertSafe(String table, Map<String, Object> row, List<String> ignoreKeys) {
        Map<String, Object> prepared = fixtureRowPreparer.prepare(table, row, ignoreKeys);
        return rowWithGeneratedKeys(database.insertSafe(table, prepared, List.of()));
    }

    public List<Map<String, Object>> insertRows(String table, List<Map<String, Object>> rows) {
        return insertRows(table, rows, List.of());
    }

    public List<Map<String, Object>> insertRows(String table, List<Map<String, Object>> rows, List<String> ignoreKeys) {
        if (rows == null || rows.isEmpty()) {
            database.insertRows(table, List.of());
            return List.of();
        }
        int size = rows.size();
        List<Map<String, Object>> prepared = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            prepared.add(fixtureRowPreparer.prepare(table, rows.get(i), ignoreKeys));
        }
        List<InsertResult> inserted = database.insertRows(table, prepared);
        List<Map<String, Object>> results = new ArrayList<>(inserted.size());
        for (int i = 0, count = inserted.size(); i < count; i++) {
            results.add(rowWithGeneratedKeys(inserted.get(i)));
        }
        return results;
    }

    public int execute(String sql) {
        return database.execute(sql, List.of());
    }

    public int execute(String sql, List<Object> params) {
        return database.execute(sql, params);
    }

    public List<Map<String, Object>> query(String sql) {
        return database.query(sql, List.of());
    }

    public List<Map<String, Object>> query(String sql, List<Object> params) {
        return database.query(sql, params);
    }

    public void truncateTable(String table) {
        database.truncateTable(table);
    }

    public void truncateTables(List<String> tables) {
        database.truncateTables(tables);
    }

    @Override
    public void close() {
        database.close();
    }

    private static Map<String, Object> rowWithGeneratedKeys(InsertResult result) {
        Map<String, Object> generatedKeys = result.generatedKeys();
        Map<String, Object> row = result.row();
        Map<String, Object> values = LinkedHashMap.newLinkedHashMap(row.size() + 1);
        values.putAll(row);
        if (generatedKeys.isEmpty()) {
            return values;
        }
        for (String key : generatedKeys.keySet()) {
            if (!"id".equals(key)) {
                values.remove(key);
            }
        }
        if (generatedKeys.containsKey("id")) {
            values.put("id", generatedKeys.get("id"));
        } else if (!values.containsKey("id")) {
            values.put("id", generatedKeys.values().iterator().next());
        }
        return values;
    }
}
