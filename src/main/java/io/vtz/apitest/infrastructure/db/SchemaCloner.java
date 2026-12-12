package io.vtz.apitest.infrastructure.db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SchemaCloner {
    static final int BATCH_SIZE = 50;

    private SchemaCloner() {
    }

    static void clone(Connection connection, String template, String target, Map<String, String> physicalByTemplate)
            throws SQLException {
        requireSupportedObjects(connection, template);
        List<String> charset = Sql.rows(connection,
                "SELECT DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA"
                        + " WHERE SCHEMA_NAME = ?", template).getFirst();
        Sql.execute(connection, "SET SESSION FOREIGN_KEY_CHECKS = 0, sql_mode = 'NO_AUTO_VALUE_ON_ZERO'");
        Throwable failure = null;
        try {
            Sql.execute(connection, "DROP DATABASE IF EXISTS " + Sql.quote(target));
            Sql.execute(connection, "CREATE DATABASE " + Sql.quote(target)
                    + " CHARACTER SET " + charset.get(0) + " COLLATE " + charset.get(1));
            connection.setCatalog(target);
            Map<String, List<String>> tables = copyableColumns(connection, template);
            createTables(connection, template, List.copyOf(tables.keySet()), physicalByTemplate);
            copyRows(connection, template, target, tables);
            createViews(connection, template, physicalByTemplate);
            createTriggers(connection, template, physicalByTemplate);
        } catch (SQLException | RuntimeException e) {
            failure = e;
            throw e;
        } finally {
            restoreForeignKeyChecks(connection, failure);
        }
    }

    private static void createTables(
            Connection connection, String template, List<String> tableNames, Map<String, String> physicalByTemplate)
            throws SQLException {
        for (int i = 0; i < tableNames.size(); i += BATCH_SIZE) {
            List<String> chunk = tableNames.subList(i, Math.min(i + BATCH_SIZE, tableNames.size()));
            List<String> definitions = showCreateTables(connection, template, chunk);
            List<String> rewritten = new ArrayList<>(definitions.size());
            for (String definition : definitions) {
                rewritten.add(SqlQualifierRewriter.replaceQualifiers(stripTrailingSemicolon(definition), physicalByTemplate));
            }
            Sql.execute(connection, String.join(";\n", rewritten));
        }
    }

    private static List<String> showCreateTables(Connection connection, String template, List<String> tables)
            throws SQLException {
        StringBuilder batch = new StringBuilder(tables.size() * 40);
        for (int i = 0; i < tables.size(); i++) {
            if (i > 0) {
                batch.append(";\n");
            }
            batch.append("SHOW CREATE TABLE ").append(qualified(template, tables.get(i)));
        }
        List<String> definitions = new ArrayList<>(tables.size());
        try (Statement statement = connection.createStatement()) {
            statement.setEscapeProcessing(false);
            boolean isResultSet = statement.execute(batch.toString());
            while (isResultSet || statement.getUpdateCount() != -1) {
                if (isResultSet) {
                    try (ResultSet resultSet = statement.getResultSet()) {
                        if (resultSet.next()) {
                            definitions.add(resultSet.getString(2));
                        }
                    }
                }
                isResultSet = statement.getMoreResults();
            }
        }
        if (definitions.size() != tables.size()) {
            throw new SQLException("Expected " + tables.size() + " table definitions from " + template
                    + ", got " + definitions.size());
        }
        return definitions;
    }

    private static void requireSupportedObjects(Connection connection, String template) throws SQLException {
        List<String> unsupported = Sql.firstColumn(connection,
                "SELECT ROUTINE_NAME FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = ?"
                        + " UNION ALL SELECT EVENT_NAME FROM information_schema.EVENTS WHERE EVENT_SCHEMA = ?",
                template, template);
        if (!unsupported.isEmpty()) {
            throw new SQLException("Stored routines and events cannot be cloned: " + template + " has " + unsupported);
        }
    }

    private static Map<String, List<String>> copyableColumns(Connection connection, String template) throws SQLException {
        Map<String, List<String>> tables = new LinkedHashMap<>();
        for (String table : Sql.firstColumn(connection,
                "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = ?"
                        + " AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME", template)) {
            tables.put(table, new ArrayList<>());
        }
        for (List<String> column : Sql.rows(connection,
                "SELECT TABLE_NAME, COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ?"
                        + " AND EXTRA NOT LIKE '%VIRTUAL GENERATED%' AND EXTRA NOT LIKE '%STORED GENERATED%'"
                        + " ORDER BY TABLE_NAME, ORDINAL_POSITION", template)) {
            List<String> columns = tables.get(column.get(0));
            if (columns != null) {
                columns.add(column.get(1));
            }
        }
        return tables;
    }

    private static Set<String> nonEmptyTables(Connection connection, String template, List<String> tableNames)
            throws SQLException {
        Set<String> nonEmpty = new LinkedHashSet<>();
        for (int i = 0; i < tableNames.size(); i += BATCH_SIZE) {
            List<String> chunk = tableNames.subList(i, Math.min(i + BATCH_SIZE, tableNames.size()));
            String query = nonEmptyQuery(template, chunk);
            nonEmpty.addAll(Sql.firstColumn(connection, query, chunk.toArray(String[]::new)));
        }
        return nonEmpty;
    }

    static String nonEmptyQuery(String template, List<String> tables) {
        if (tables.size() == 1) {
            return "SELECT ? FROM " + qualified(template, tables.getFirst()) + " LIMIT 1";
        }
        StringBuilder query = new StringBuilder(tables.size() * 64);
        for (int i = 0; i < tables.size(); i++) {
            if (i > 0) {
                query.append(" UNION ALL ");
            }
            query.append("(SELECT ? FROM ").append(qualified(template, tables.get(i))).append(" LIMIT 1)");
        }
        return query.toString();
    }

    private static void copyRows(Connection connection, String template, String target,
                                 Map<String, List<String>> tables) throws SQLException {
        if (tables.isEmpty()) {
            return;
        }
        Set<String> nonEmpty = nonEmptyTables(connection, template, List.copyOf(tables.keySet()));
        if (nonEmpty.isEmpty()) {
            return;
        }
        List<String> inserts = new ArrayList<>(nonEmpty.size());
        for (Map.Entry<String, List<String>> table : tables.entrySet()) {
            if (!nonEmpty.contains(table.getKey()) || table.getValue().isEmpty()) {
                continue;
            }
            String columns = quotedColumns(table.getValue());
            inserts.add("INSERT INTO " + qualified(target, table.getKey()) + " (" + columns + ")"
                    + " SELECT " + columns + " FROM " + qualified(template, table.getKey()));
        }
        if (inserts.isEmpty()) {
            return;
        }
        Sql.execute(connection, "SET SESSION UNIQUE_CHECKS = 0");
        connection.setAutoCommit(false);
        Throwable failure = null;
        try {
            for (int i = 0; i < inserts.size(); i += BATCH_SIZE) {
                List<String> chunk = inserts.subList(i, Math.min(i + BATCH_SIZE, inserts.size()));
                Sql.execute(connection, String.join(";\n", chunk));
            }
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            failure = e;
            try {
                connection.rollback();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        } finally {
            restoreCopyRowsSession(connection, failure);
        }
    }

    private static void restoreCopyRowsSession(Connection connection, Throwable failure) throws SQLException {
        SQLException restoreError = null;
        try {
            connection.setAutoCommit(true);
        } catch (SQLException e) {
            restoreError = e;
        }
        try {
            Sql.execute(connection, "SET SESSION UNIQUE_CHECKS = 1");
        } catch (SQLException e) {
            if (restoreError == null) {
                restoreError = e;
            } else {
                restoreError.addSuppressed(e);
            }
        }
        if (restoreError != null) {
            if (failure != null) {
                failure.addSuppressed(restoreError);
            } else {
                throw restoreError;
            }
        }
    }

    private static void restoreForeignKeyChecks(Connection connection, Throwable failure) throws SQLException {
        try {
            Sql.execute(connection, "SET SESSION FOREIGN_KEY_CHECKS = 1");
        } catch (SQLException e) {
            if (failure != null) {
                failure.addSuppressed(e);
            } else {
                throw e;
            }
        }
    }

    private static String quotedColumns(List<String> columns) {
        StringBuilder result = new StringBuilder(columns.size() * 16);
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                result.append(", ");
            }
            result.append(Sql.quote(columns.get(i)));
        }
        return result.toString();
    }

    private static String stripTrailingSemicolon(String sql) {
        int end = sql.length();
        while (end > 0 && Character.isWhitespace(sql.charAt(end - 1))) {
            end--;
        }
        if (end > 0 && sql.charAt(end - 1) == ';') {
            return sql.substring(0, end - 1);
        }
        return sql;
    }

    private static void createViews(Connection connection, String template, Map<String, String> physicalByTemplate)
            throws SQLException {
        List<String> pending = new ArrayList<>(Sql.firstColumn(connection,
                "SELECT TABLE_NAME FROM information_schema.VIEWS WHERE TABLE_SCHEMA = ? ORDER BY TABLE_NAME", template));
        while (!pending.isEmpty()) {
            SQLException lastFailure = null;
            int before = pending.size();
            for (String view : List.copyOf(pending)) {
                String definition = Sql.rows(connection, "SHOW CREATE VIEW " + qualified(template, view)).getFirst().get(1);
                try {
                    Sql.execute(connection, SqlQualifierRewriter.replaceQualifiers(definition, physicalByTemplate));
                    pending.remove(view);
                } catch (SQLException e) {
                    lastFailure = e;
                }
            }
            if (pending.size() == before) {
                throw lastFailure;
            }
        }
    }

    private static void createTriggers(Connection connection, String template, Map<String, String> physicalByTemplate)
            throws SQLException {
        for (String trigger : Sql.firstColumn(connection,
                "SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = ?"
                        + " ORDER BY EVENT_OBJECT_TABLE, ACTION_TIMING, EVENT_MANIPULATION, ACTION_ORDER", template)) {
            List<String> shown = Sql.rows(connection, "SHOW CREATE TRIGGER " + qualified(template, trigger)).getFirst();
            Sql.update(connection, "SET SESSION sql_mode = ?", shown.get(1));
            Sql.execute(connection, SqlQualifierRewriter.replaceQualifiers(shown.get(2), physicalByTemplate));
        }
    }

    private static String qualified(String database, String name) {
        return Sql.quote(database) + "." + Sql.quote(name);
    }
}
