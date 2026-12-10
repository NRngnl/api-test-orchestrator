package io.vtz.apitest.infrastructure.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SchemaCloner {
    private SchemaCloner() {
    }

    static void clone(Connection connection, String template, String target, Map<String, String> physicalByTemplate)
            throws SQLException {
        requireSupportedObjects(connection, template);
        List<String> charset = Sql.rows(connection,
                "SELECT DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA"
                        + " WHERE SCHEMA_NAME = ?", template).getFirst();
        Sql.execute(connection, "SET SESSION FOREIGN_KEY_CHECKS = 0, sql_mode = 'NO_AUTO_VALUE_ON_ZERO'");
        Sql.execute(connection, "DROP DATABASE IF EXISTS " + Sql.quote(target));
        Sql.execute(connection, "CREATE DATABASE " + Sql.quote(target)
                + " CHARACTER SET " + charset.get(0) + " COLLATE " + charset.get(1));
        connection.setCatalog(target);
        Map<String, List<String>> tables = copyableColumns(connection, template);
        for (String table : tables.keySet()) {
            String definition = Sql.rows(connection, "SHOW CREATE TABLE " + qualified(template, table)).getFirst().get(1);
            Sql.execute(connection, SqlQualifierRewriter.replaceQualifiers(definition, physicalByTemplate));
        }
        copyRows(connection, template, target, tables);
        createViews(connection, template, physicalByTemplate);
        createTriggers(connection, template, physicalByTemplate);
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

    private static void copyRows(Connection connection, String template, String target,
                                 Map<String, List<String>> tables) throws SQLException {
        connection.setAutoCommit(false);
        try {
            for (Map.Entry<String, List<String>> table : tables.entrySet()) {
                String columns = String.join(", ", table.getValue().stream().map(Sql::quote).toList());
                Sql.execute(connection, "INSERT INTO " + qualified(target, table.getKey()) + " (" + columns + ")"
                        + " SELECT " + columns + " FROM " + qualified(template, table.getKey()));
            }
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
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
