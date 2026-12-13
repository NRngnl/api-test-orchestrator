package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

final class TemplateLoader {
    @FunctionalInterface
    interface Sessions {
        Connection open() throws SQLException;
    }

    static final String RECORDS = Sql.quote(DatabaseNames.META_DATABASE) + ".`templates`";

    private static final int NO_SUCH_TABLE = 1146;
    private static final int UNKNOWN_DATABASE = 1049;
    private static final int RELOAD_LOCK_WAIT_TIMEOUT_SECONDS = 600;

    private record LoadedFile(String name, String content, boolean mayMutateSession) {
    }

    private TemplateLoader() {
    }

    static void ensureCurrent(Sessions sessions, LogicalDatabase database, DatabaseNames names) throws SQLException {
        try (Connection connection = sessions.open()) {
            ensureCurrent(connection, sessions, database, names);
        }
    }

    static void ensureCurrent(Connection connection, Sessions sessions, LogicalDatabase database, DatabaseNames names)
            throws SQLException {
        SqlSources sources = SqlSources.resolve(database.initSql());
        ensureCurrent(connection, sessions, sources, database, names);
    }

    private static void ensureCurrent(
            Connection connection, Sessions sessions, SqlSources sources, LogicalDatabase database, DatabaseNames names)
            throws SQLException {
        String template = names.template(database.name());
        String hash = sources.hash(names.logical());
        List<String> recorded = recordedHash(connection, template);
        boolean loaded = !Sql.rows(connection,
                "SELECT 1 FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = ?", template).isEmpty();
        if (loaded && recorded.equals(List.of(hash))) {
            return;
        }
        List<LoadedFile> files = new ArrayList<>(sources.files().size());
        for (SqlSources.SqlFile file : sources.files()) {
            String content = file.content();
            InitSqlGuard.Inspection inspection = InitSqlGuard.inspect(content);
            if (inspection.forbiddenStatement() != null) {
                throw new SQLException("Cannot load " + file.name() + " into " + template + ": "
                        + inspection.forbiddenStatement() + " is not allowed in initSql");
            }
            files.add(new LoadedFile(file.name(), content, inspection.mayMutateSession()));
        }
        Sql.execute(connection, "SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED");
        Sql.execute(connection, "SET SESSION innodb_lock_wait_timeout = " + RELOAD_LOCK_WAIT_TIMEOUT_SECONDS);
        if (!recorded.isEmpty()) {
            Sql.update(connection, "DELETE FROM " + RECORDS + " WHERE template_name = ?", template);
        }
        Sql.execute(connection, "SET SESSION FOREIGN_KEY_CHECKS = 0");
        Sql.execute(connection, "DROP DATABASE IF EXISTS " + Sql.quote(template));
        Sql.execute(connection, "CREATE DATABASE " + Sql.quote(template));
        loadFiles(sessions, files, template, names.templateByLogical());
        requireNoLogicalReferences(connection, template, names.logical());
        Sql.update(connection, "INSERT INTO " + RECORDS + " (template_name, source_hash) VALUES (?, ?)", template, hash);
    }

    private static List<String> recordedHash(Connection connection, String template) throws SQLException {
        try {
            return Sql.firstColumn(connection,
                    "SELECT source_hash FROM " + RECORDS + " WHERE template_name = ?", template);
        } catch (SQLException e) {
            if (!isMissingRecords(e)) {
                throw e;
            }
            ensureRecords(connection);
            return List.of();
        }
    }

    private static boolean isMissingRecords(SQLException e) {
        return e.getErrorCode() == NO_SUCH_TABLE
                || e.getErrorCode() == UNKNOWN_DATABASE
                || "42S02".equals(e.getSQLState());
    }

    private static void loadFiles(
            Sessions sessions, List<LoadedFile> files, String template, Map<String, String> templateByLogical)
            throws SQLException {
        Connection shared = null;
        String lastSharedFile = null;
        try {
            for (LoadedFile file : files) {
                String rewritten = SqlQualifierRewriter.replaceQualifiers(file.content(), templateByLogical);
                if (file.mayMutateSession()) {
                    loadIsolated(sessions, file.name(), rewritten, template);
                } else {
                    try {
                        if (shared == null) {
                            shared = sessions.open();
                            shared.setCatalog(template);
                        }
                        Sql.execute(shared, rewritten);
                        lastSharedFile = file.name();
                    } catch (SQLException e) {
                        throw new SQLException(
                                "Failed to load " + file.name() + " into " + template + ": " + e.getMessage(), e);
                    }
                }
            }
            if (shared != null) {
                try {
                    verifyCurrentDatabase(shared, template);
                } catch (SQLException e) {
                    throw new SQLException(
                            "Failed to load " + lastSharedFile + " into " + template + ": " + e.getMessage(), e);
                }
            }
        } finally {
            if (shared != null) {
                shared.close();
            }
        }
    }

    private static void loadIsolated(Sessions sessions, String fileName, String rewritten, String template)
            throws SQLException {
        try (Connection session = sessions.open()) {
            session.setCatalog(template);
            Sql.execute(session, rewritten);
            verifyCurrentDatabase(session, template);
        } catch (SQLException e) {
            throw new SQLException("Failed to load " + fileName + " into " + template + ": " + e.getMessage(), e);
        }
    }

    private static void verifyCurrentDatabase(Connection session, String template) throws SQLException {
        String current = Sql.firstColumn(session, "SELECT DATABASE()").getFirst();
        if (!template.equals(current)) {
            throw new SQLException("the file changed the current database to " + current);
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
