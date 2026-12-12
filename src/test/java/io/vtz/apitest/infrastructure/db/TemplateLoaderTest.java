package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TemplateLoaderTest {
    @TempDir
    Path tempDir;

    @Test
    void reusesOneSessionForNonMutatingFilesAndIsolatesMutatingFiles() throws IOException, SQLException {
        Path sqlDir = Files.createDirectory(tempDir.resolve("orders"));
        Files.writeString(sqlDir.resolve("01_a.sql"), "CREATE TABLE a (id INT);");
        Files.writeString(sqlDir.resolve("02_b.sql"), "INSERT INTO a VALUES (1);");
        Files.writeString(sqlDir.resolve("03_set.sql"), "SET SESSION sql_mode = 'ANSI_QUOTES';\nCREATE TABLE b (id INT);");
        Files.writeString(sqlDir.resolve("04_c.sql"), "INSERT INTO a VALUES (2);");

        DatabaseNames names = new DatabaseNames(List.of("orders"), 1);
        LogicalDatabase db = new LogicalDatabase("orders", List.of(sqlDir));
        FakeSessionFactory factory = new FakeSessionFactory(null, false);

        try (Connection main = factory.open()) {
            TemplateLoader.ensureCurrent(main, factory::open, db, names);
        }

        assertEquals(3, factory.opened.get());
        assertTrue(factory.executed.stream().anyMatch(sql -> sql.startsWith("CREATE TABLE IF NOT EXISTS")));
        assertTrue(factory.executed.stream().anyMatch(sql -> sql.equals("SET SESSION innodb_lock_wait_timeout = 600")));
    }

    @Test
    void warmCacheHitSkipsEnsureRecordsDdlAndOpensNoExtraSessions() throws IOException, SQLException {
        Path sqlDir = Files.createDirectory(tempDir.resolve("orders"));
        Files.writeString(sqlDir.resolve("01_a.sql"), "CREATE TABLE a (id INT);");
        DatabaseNames names = new DatabaseNames(List.of("orders"), 1);
        LogicalDatabase db = new LogicalDatabase("orders", List.of(sqlDir));
        String hash = SqlSources.resolve(db.initSql()).hash(names.logical());

        FakeSessionFactory factory = new FakeSessionFactory(hash, true);

        try (Connection main = factory.open()) {
            TemplateLoader.ensureCurrent(main, factory::open, db, names);
        }

        assertEquals(1, factory.opened.get());
        assertFalse(factory.executed.stream().anyMatch(sql -> sql.startsWith("CREATE TABLE IF NOT EXISTS")));
        assertFalse(factory.executed.stream().anyMatch(sql -> sql.startsWith("CREATE DATABASE IF NOT EXISTS")));
    }

    private static final class FakeSessionFactory {
        private final String existingHash;
        private final boolean recordsTableExists;
        private final AtomicInteger opened = new AtomicInteger();
        private final List<String> executed = new ArrayList<>();

        private FakeSessionFactory(String existingHash, boolean recordsTableExists) {
            this.existingHash = existingHash;
            this.recordsTableExists = recordsTableExists;
        }

        Connection open() {
            opened.incrementAndGet();
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "createStatement" -> createStatement();
                        case "prepareStatement" -> createPreparedStatement((String) args[0]);
                        case "setCatalog", "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private Statement createStatement() {
            return (Statement) Proxy.newProxyInstance(
                    Statement.class.getClassLoader(),
                    new Class<?>[]{Statement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setEscapeProcessing", "close" -> null;
                        case "execute" -> {
                            executed.add((String) args[0]);
                            yield false;
                        }
                        case "getUpdateCount" -> -1;
                        case "getMoreResults" -> false;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private PreparedStatement createPreparedStatement(String sql) {
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setString", "close" -> null;
                        case "executeUpdate" -> 1;
                        case "executeQuery" -> queryResult(sql);
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private ResultSet queryResult(String sql) throws SQLException {
            if (sql.contains("SELECT source_hash")) {
                if (!recordsTableExists) {
                    throw new SQLException("Table doesn't exist", "42S02", 1146);
                }
                return resultSet(existingHash == null ? List.of() : List.of(List.of(existingHash)));
            }
            if (sql.contains("information_schema.SCHEMATA")) {
                return resultSet(existingHash == null ? List.of() : List.of(List.of("1")));
            }
            if (sql.equals("SELECT DATABASE()")) {
                return resultSet(List.of(List.of("orders_tpl")));
            }
            return resultSet(List.of());
        }

        private static ResultSet resultSet(List<List<String>> rows) {
            int cols = rows.isEmpty() ? 1 : rows.getFirst().size();
            ResultSetMetaData metaData = (ResultSetMetaData) Proxy.newProxyInstance(
                    ResultSetMetaData.class.getClassLoader(),
                    new Class<?>[]{ResultSetMetaData.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getColumnCount" -> cols;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            int[] index = {-1};
            return (ResultSet) Proxy.newProxyInstance(
                    ResultSet.class.getClassLoader(),
                    new Class<?>[]{ResultSet.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getMetaData" -> metaData;
                        case "next" -> ++index[0] < rows.size();
                        case "getString" -> rows.get(index[0]).get((Integer) args[0] - 1);
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
