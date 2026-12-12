package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.port.DatabasePort;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.db.InsertResult;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JdbcDatabaseGateway implements DatabasePort {
    private final HikariDataSource dataSource;

    public JdbcDatabaseGateway(DatabaseTarget target) {
        this.dataSource = new HikariDataSource(createConfig(target));
    }

    static HikariConfig createConfig(DatabaseTarget target) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(target.jdbcUrl());
        config.setUsername(target.username());
        config.setPassword(target.password());
        config.setMaximumPoolSize(8);
        config.setMinimumIdle(0);
        if (target.jdbcUrl() != null && target.jdbcUrl().startsWith("jdbc:mysql:")) {
            config.addDataSourceProperty("cachePrepStmts", "true");
            config.addDataSourceProperty("prepStmtCacheSize", "250");
            config.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
            config.addDataSourceProperty("elideSetAutoCommits", "true");
            config.addDataSourceProperty("maintainTimeStats", "false");
            config.addDataSourceProperty("useLocalSessionState", "true");
            config.addDataSourceProperty("cacheServerConfiguration", "true");
            config.addDataSourceProperty("cacheResultSetMetadata", "true");
            config.addDataSourceProperty("rewriteBatchedStatements", "true");
            config.addDataSourceProperty("alwaysSendSetIsolation", "false");
            config.addDataSourceProperty("enableQueryTimeouts", "false");
        }
        return config;
    }

    @Override
    public InsertResult insertSafe(String table, Map<String, Object> row, List<String> ignoreKeys) {
        requireIdentifier(table);
        Map<String, Object> values = copyFilteredRow(row, ignoreKeys);
        String sql = buildInsertSql(table, values.keySet());
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bindValues(statement, values.values());
            int affected = statement.executeUpdate();
            Map<String, Object> keys = readGeneratedKeys(statement);
            return new InsertResult(affected, keys, values);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to insert into " + table + ": " + e.getMessage(), e);
        }
    }

    @Override
    public List<InsertResult> insertRows(String table, List<Map<String, Object>> rows) {
        requireIdentifier(table);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        int total = rows.size();
        if (total == 1) {
            return List.of(insertSafe(table, rows.getFirst(), List.of()));
        }
        List<List<String>> batchColumns = new ArrayList<>();
        int[] batchBounds = new int[total + 1];
        int batchCount = 0;
        int index = 0;
        while (index < total) {
            List<String> columns = validatedColumns(rows.get(index));
            batchColumns.add(columns);
            batchBounds[batchCount] = index;
            int end = index + 1;
            while (end < total && hasSameColumns(rows.get(end), columns)) {
                end++;
            }
            batchCount++;
            batchBounds[batchCount] = end;
            index = end;
        }

        List<InsertResult> results = new ArrayList<>(total);
        try (Connection connection = dataSource.getConnection()) {
            for (int b = 0; b < batchCount; b++) {
                executeInsertBatch(
                        connection,
                        table,
                        batchColumns.get(b),
                        rows,
                        batchBounds[b],
                        batchBounds[b + 1],
                        results);
            }
            return results;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to insert rows into " + table + ": " + e.getMessage(), e);
        }
    }

    @Override
    public int execute(String sql, List<Object> params) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bindList(statement, params);
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to execute SQL: " + e.getMessage(), e);
        }
    }

    @Override
    public List<Map<String, Object>> query(String sql, List<Object> params) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bindList(statement, params);
            try (ResultSet resultSet = statement.executeQuery()) {
                return readRows(resultSet);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query SQL: " + e.getMessage(), e);
        }
    }

    @Override
    public void truncateTable(String table) {
        requireIdentifier(table);
        execute("TRUNCATE TABLE " + table, List.of());
    }

    @Override
    public void truncateTables(List<String> tables) {
        if (tables == null || tables.isEmpty()) {
            return;
        }
        int size = tables.size();
        for (int i = 0; i < size; i++) {
            requireIdentifier(tables.get(i));
        }
        if (size == 1) {
            execute("TRUNCATE TABLE " + tables.getFirst(), List.of());
            return;
        }
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            for (int i = 0; i < size; i++) {
                statement.addBatch("TRUNCATE TABLE " + tables.get(i));
            }
            statement.executeBatch();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to truncate tables " + tables + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        dataSource.close();
    }

    private static void executeInsertBatch(
            Connection connection,
            String table,
            List<String> columns,
            List<Map<String, Object>> rows,
            int from,
            int to,
            List<InsertResult> results) throws SQLException {
        String sql = buildInsertSql(table, columns);
        int batchSize = to - from;
        int columnCount = columns.size();
        try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            for (int r = from; r < to; r++) {
                Map<String, Object> row = rows.get(r);
                for (int c = 0; c < columnCount; c++) {
                    bindValue(statement, c + 1, row.get(columns.get(c)));
                }
                statement.addBatch();
            }
            int[] counts = statement.executeBatch();
            List<Map<String, Object>> generatedKeys = readBatchGeneratedKeys(statement, batchSize);
            int keyCount = generatedKeys.size();
            for (int i = 0; i < batchSize; i++) {
                int rawCount = i < counts.length ? counts[i] : 1;
                int affected = rawCount == Statement.SUCCESS_NO_INFO ? 1 : rawCount;
                Map<String, Object> keys = i < keyCount ? generatedKeys.get(i) : Map.of();
                results.add(new InsertResult(affected, keys, copyFilteredRow(rows.get(from + i), List.of())));
            }
        }
    }

    private static Map<String, Object> copyFilteredRow(Map<String, Object> row, List<String> ignoreKeys) {
        if (row == null || row.isEmpty()) {
            return LinkedHashMap.newLinkedHashMap(0);
        }
        Map<String, Object> values = LinkedHashMap.newLinkedHashMap(row.size());
        values.putAll(row);
        if (ignoreKeys != null && !ignoreKeys.isEmpty()) {
            for (int i = 0, size = ignoreKeys.size(); i < size; i++) {
                values.remove(ignoreKeys.get(i));
            }
        }
        return values;
    }

    private static List<String> validatedColumns(Map<String, Object> row) {
        if (row == null || row.isEmpty()) {
            return List.of();
        }
        List<String> columns = new ArrayList<>(row.size());
        for (String key : row.keySet()) {
            requireIdentifier(key);
            columns.add(key);
        }
        return columns;
    }

    private static boolean hasSameColumns(Map<String, Object> row, List<String> columns) {
        if (row == null || row.isEmpty()) {
            return columns.isEmpty();
        }
        int size = columns.size();
        if (row.size() != size) {
            return false;
        }
        for (int i = 0; i < size; i++) {
            if (!row.containsKey(columns.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static String buildInsertSql(String table, Collection<String> columns) {
        StringBuilder sql = new StringBuilder(32 + columns.size() * 16)
                .append("INSERT INTO ")
                .append(table)
                .append(" (");
        int count = 0;
        for (String key : columns) {
            requireIdentifier(key);
            if (count++ > 0) {
                sql.append(", ");
            }
            sql.append(key);
        }
        sql.append(") VALUES (");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append('?');
        }
        sql.append(')');
        return sql.toString();
    }

    private static void bindList(PreparedStatement statement, List<Object> params) throws SQLException {
        if (params == null || params.isEmpty()) {
            return;
        }
        for (int i = 0, size = params.size(); i < size; i++) {
            bindValue(statement, i + 1, params.get(i));
        }
    }

    private static void bindValues(PreparedStatement statement, Collection<Object> params) throws SQLException {
        if (params == null || params.isEmpty()) {
            return;
        }
        int index = 1;
        for (Object value : params) {
            bindValue(statement, index++, value);
        }
    }

    private static void bindValue(PreparedStatement statement, int index, Object value) throws SQLException {
        if (value instanceof Date date) {
            statement.setDate(index, date);
        } else if (value instanceof Timestamp timestamp) {
            statement.setTimestamp(index, timestamp);
        } else if (value instanceof LocalDate localDate) {
            statement.setDate(index, Date.valueOf(localDate));
        } else if (value instanceof LocalDateTime localDateTime) {
            statement.setTimestamp(index, Timestamp.valueOf(localDateTime));
        } else {
            statement.setObject(index, value);
        }
    }

    private static Map<String, Object> readGeneratedKeys(Statement statement) throws SQLException {
        try (ResultSet resultSet = statement.getGeneratedKeys()) {
            if (resultSet == null || !resultSet.next()) {
                return Map.of();
            }
            ResultSetMetaData metaData = resultSet.getMetaData();
            int columns = metaData.getColumnCount();
            Map<String, Object> keys = LinkedHashMap.newLinkedHashMap(columns);
            for (int i = 1; i <= columns; i++) {
                keys.put(metaData.getColumnLabel(i), resultSet.getObject(i));
            }
            return keys;
        }
    }

    private static List<Map<String, Object>> readBatchGeneratedKeys(Statement statement, int expectedCount)
            throws SQLException {
        try (ResultSet resultSet = statement.getGeneratedKeys()) {
            if (resultSet == null || !resultSet.next()) {
                return List.of();
            }
            ResultSetMetaData metaData = resultSet.getMetaData();
            int columns = metaData.getColumnCount();
            String[] labels = new String[columns];
            for (int i = 0; i < columns; i++) {
                labels[i] = metaData.getColumnLabel(i + 1);
            }
            List<Map<String, Object>> keysList = new ArrayList<>(expectedCount);
            do {
                keysList.add(readRow(resultSet, labels, columns));
            } while (resultSet.next());
            return keysList;
        }
    }

    static List<Map<String, Object>> readRows(ResultSet resultSet) throws SQLException {
        if (!resultSet.next()) {
            return new ArrayList<>(0);
        }
        ResultSetMetaData metaData = resultSet.getMetaData();
        int columns = metaData.getColumnCount();
        String[] labels = new String[columns];
        for (int i = 0; i < columns; i++) {
            labels[i] = metaData.getColumnLabel(i + 1);
        }
        Map<String, Object> firstRow = readRow(resultSet, labels, columns);
        if (!resultSet.next()) {
            List<Map<String, Object>> single = new ArrayList<>(1);
            single.add(firstRow);
            return single;
        }
        List<Map<String, Object>> rows = new ArrayList<>(4);
        rows.add(firstRow);
        do {
            rows.add(readRow(resultSet, labels, columns));
        } while (resultSet.next());
        return rows;
    }

    private static Map<String, Object> readRow(ResultSet resultSet, String[] labels, int columns) throws SQLException {
        Map<String, Object> row = LinkedHashMap.newLinkedHashMap(columns);
        for (int i = 0; i < columns; i++) {
            row.put(labels[i], resultSet.getObject(i + 1));
        }
        return row;
    }

    private static void requireIdentifier(String value) {
        if (!isValidIdentifier(value)) {
            throw new IllegalArgumentException("Unsafe SQL identifier: " + value);
        }
    }

    private static boolean isValidIdentifier(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        if (!isIdentifierStart(first)) {
            return false;
        }
        for (int i = 1, length = value.length(); i < length; i++) {
            if (!isIdentifierPart(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIdentifierStart(char ch) {
        return (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || ch == '_';
    }

    private static boolean isIdentifierPart(char ch) {
        return isIdentifierStart(ch) || (ch >= '0' && ch <= '9');
    }
}
