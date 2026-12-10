package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class TemplateLoader {
    @FunctionalInterface
    interface Sessions {
        Connection open() throws SQLException;
    }

    private static final String RECORDS = Sql.quote(DatabaseNames.META_DATABASE) + ".`templates`";

    private TemplateLoader() {
    }

    static void ensureCurrent(Sessions sessions, LogicalDatabase database, DatabaseNames names) throws SQLException {
        SqlSources sources = SqlSources.resolve(database.initSql());
        try (Connection connection = sessions.open()) {
            ensureCurrent(connection, sessions, sources, database, names);
        }
    }

    private static void ensureCurrent(
            Connection connection, Sessions sessions, SqlSources sources, LogicalDatabase database, DatabaseNames names)
            throws SQLException {
        String template = names.template(database.name());
        ensureRecords(connection);
        String hash = sources.hash(names.logical());
        List<String> recorded = Sql.firstColumn(connection,
                "SELECT source_hash FROM " + RECORDS + " WHERE template_name = ?", template);
        boolean loaded = !Sql.rows(connection,
                "SELECT 1 FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = ?", template).isEmpty();
        if (loaded && recorded.equals(List.of(hash))) {
            return;
        }
        for (SqlSources.SqlFile file : sources.files()) {
            String forbidden = InitSqlGuard.forbiddenStatement(file.content());
            if (forbidden != null) {
                throw new SQLException("Cannot load " + file.name() + " into " + template + ": "
                        + forbidden + " is not allowed in initSql");
            }
        }
        Sql.update(connection, "DELETE FROM " + RECORDS + " WHERE template_name = ?", template);
        Sql.execute(connection, "SET SESSION FOREIGN_KEY_CHECKS = 0");
        Sql.execute(connection, "DROP DATABASE IF EXISTS " + Sql.quote(template));
        Sql.execute(connection, "CREATE DATABASE " + Sql.quote(template));
        for (SqlSources.SqlFile file : sources.files()) {
            load(sessions, file, template, names);
        }
        requireNoLogicalReferences(connection, template, names.logical());
        Sql.update(connection, "INSERT INTO " + RECORDS + " (template_name, source_hash) VALUES (?, ?)", template, hash);
    }

    private static void load(Sessions sessions, SqlSources.SqlFile file, String template, DatabaseNames names)
            throws SQLException {
        try (Connection session = sessions.open()) {
            session.setCatalog(template);
            Sql.execute(session, SqlQualifierRewriter.replaceQualifiers(file.content(), names.templateByLogical()));
            String current = Sql.firstColumn(session, "SELECT DATABASE()").getFirst();
            if (!template.equals(current)) {
                throw new SQLException("the file changed the current database to " + current);
            }
        } catch (SQLException e) {
            throw new SQLException("Failed to load " + file.name() + " into " + template + ": " + e.getMessage(), e);
        }
    }

    private static void requireNoLogicalReferences(Connection connection, String template, List<String> logical)
            throws SQLException {
        String marks = String.join(", ", Collections.nCopies(logical.size(), "?"));
        List<String> scope = new ArrayList<>(List.of(template));
        scope.addAll(logical);
        List<String> clashes = Sql.firstColumn(connection,
                "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME IN (" + marks + ")",
                scope.toArray(String[]::new));
        if (!clashes.isEmpty()) {
            throw new SQLException("Template " + template + " has tables or views named like logical databases " + clashes
                    + ", so a qualifier such as " + clashes.getFirst() + ".id cannot be told from a column");
        }
        List<String> scopeTwice = new ArrayList<>(scope);
        scopeTwice.addAll(scope);
        List<String> references = Sql.firstColumn(connection,
                "SELECT TABLE_SCHEMA FROM information_schema.VIEW_TABLE_USAGE WHERE VIEW_SCHEMA = ? AND TABLE_SCHEMA IN (" + marks + ")"
                        + " UNION SELECT UNIQUE_CONSTRAINT_SCHEMA FROM information_schema.REFERENTIAL_CONSTRAINTS"
                        + " WHERE CONSTRAINT_SCHEMA = ? AND UNIQUE_CONSTRAINT_SCHEMA IN (" + marks + ")",
                scopeTwice.toArray(String[]::new));
        if (!references.isEmpty()) {
            throw new SQLException("Template " + template + " has views or foreign keys on the logical databases "
                    + references + ", which ato could not map to the template. Write qualified names as name.table"
                    + " with no spaces around the dot");
        }
        for (List<String> trigger : Sql.rows(connection,
                "SELECT TRIGGER_NAME, ACTION_STATEMENT FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = ?", template)) {
            if (SqlQualifierRewriter.mentionsAny(trigger.get(1), logical)) {
                throw new SQLException("Template " + template + " has trigger " + trigger.get(0)
                        + " that still names a logical database, which ato could not map to the template."
                        + " Write qualified names as name.table with no spaces around the dot");
            }
        }
    }

    private static void ensureRecords(Connection connection) throws SQLException {
        Sql.execute(connection, "CREATE DATABASE IF NOT EXISTS " + Sql.quote(DatabaseNames.META_DATABASE));
        Sql.execute(connection, "CREATE TABLE IF NOT EXISTS " + RECORDS
                + " (template_name VARCHAR(64) NOT NULL PRIMARY KEY, source_hash CHAR(64) NOT NULL)");
    }
}
