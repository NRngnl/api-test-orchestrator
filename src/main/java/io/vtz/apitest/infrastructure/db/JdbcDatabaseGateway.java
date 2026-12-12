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
import java.util.regex.Pattern;

public class JdbcDatabaseGateway implements DatabasePort {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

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
        }
        return config;
    }

    @Override
    public InsertResult insertSafe(String table, Map<String, Object> row, List<String> ignoreKeys) {
        requireIdentifier(table);
        Map<String, Object> values = LinkedHashMap.newLinkedHashMap(row == null ? 0 : row.size());
        if (row != null) {
            values.putAll(row);
        }
        if (ignoreKeys != null && !ignoreKeys.isEmpty()) {
            for (String key : ignoreKeys) {
                values.remove(key);
            }
        }
        StringBuilder sql = new StringBuilder(32 + values.size() * 16)
                .append("INSERT INTO ")
                .append(table)
                .append(" (");
        int count = 0;
        for (String key : values.keySet()) {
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

        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql.toString(), Statement.RETURN_GENERATED_KEYS)) {
            bind(statement, values.values());
            int affected = statement.executeUpdate();
            Map<String, Object> keys = readGeneratedKeys(statement);
            return new InsertResult(affected, keys, values);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to insert into " + table + ": " + e.getMessage(), e);
        }
    }

    @Override
    public int execute(String sql, List<Object> params) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, params);
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to execute SQL: " + e.getMessage(), e);
        }
    }

    @Override
    public List<Map<String, Object>> query(String sql, List<Object> params) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, params);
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
    public void close() {
        dataSource.close();
    }

    private static void bind(PreparedStatement statement, Collection<Object> params) throws SQLException {
        if (params == null || params.isEmpty()) {
            return;
        }
        int index = 1;
        for (Object value : params) {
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
            index++;
        }
    }

    private static Map<String, Object> readGeneratedKeys(Statement statement) throws SQLException {
        try (ResultSet resultSet = statement.getGeneratedKeys()) {
            if (!resultSet.next()) {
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

    static List<Map<String, Object>> readRows(ResultSet resultSet) throws SQLException {
        ResultSetMetaData metaData = resultSet.getMetaData();
        int columns = metaData.getColumnCount();
        String[] labels = new String[columns];
        for (int i = 0; i < columns; i++) {
            labels[i] = metaData.getColumnLabel(i + 1);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        while (resultSet.next()) {
            Map<String, Object> row = LinkedHashMap.newLinkedHashMap(columns);
            for (int i = 0; i < columns; i++) {
                row.put(labels[i], resultSet.getObject(i + 1));
            }
            rows.add(row);
        }
        return rows;
    }

    private static void requireIdentifier(String value) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException("Unsafe SQL identifier: " + value);
        }
    }
}
