package io.vtz.apitest.infrastructure.db;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaClonerTest {
    @Test
    void batchesShowCreateTableAndCreateTableAndCopiesOnlyNonEmptyTablesWithUniqueChecksRestored() throws SQLException {
        List<String> tables = new ArrayList<>();
        for (int i = 1; i <= 55; i++) {
            tables.add("t" + i);
        }
        FakeMysqlConnection fake = new FakeMysqlConnection(tables, Set.of("t2", "t54"), false);

        SchemaCloner.clone(fake.connection(), "orders_tpl", "orders_w1", Map.of("orders_tpl", "orders_w1"));

        List<String> showBatches = fake.executed.stream().filter(sql -> sql.startsWith("SHOW CREATE TABLE")).toList();
        List<String> createBatches = fake.executed.stream().filter(sql -> sql.startsWith("CREATE TABLE")).toList();
        List<String> nonEmptyQueries = fake.prepared.stream().filter(sql -> sql.contains("LIMIT 1")).toList();
        List<String> insertBatches = fake.executed.stream().filter(sql -> sql.startsWith("INSERT INTO")).toList();

        assertEquals(2, showBatches.size());
        assertEquals(2, createBatches.size());
        assertEquals(2, nonEmptyQueries.size());
        assertEquals(1, insertBatches.size());
        assertTrue(createBatches.getFirst().contains("orders_w1"));
        assertFalse(createBatches.getFirst().contains("orders_tpl"));
        assertTrue(insertBatches.getFirst().contains("`orders_w1`.`t2`"));
        assertTrue(insertBatches.getFirst().contains("`orders_w1`.`t54`"));
        assertFalse(insertBatches.getFirst().contains("`orders_w1`.`t1`"));

        int uniqueOff = fake.events.indexOf("exec:SET SESSION UNIQUE_CHECKS = 0");
        int autoCommitOff = fake.events.indexOf("autoCommit:false");
        int commit = fake.events.indexOf("commit");
        int autoCommitOn = fake.events.indexOf("autoCommit:true");
        int uniqueOn = fake.events.indexOf("exec:SET SESSION UNIQUE_CHECKS = 1");
        int fkOn = fake.events.indexOf("exec:SET SESSION FOREIGN_KEY_CHECKS = 1");
        assertTrue(uniqueOff >= 0 && uniqueOff < autoCommitOff);
        assertTrue(autoCommitOff < commit && commit < autoCommitOn && autoCommitOn < uniqueOn);
        assertTrue(fkOn > uniqueOn);
        assertTrue(fake.executed.stream().noneMatch(sql -> sql.toLowerCase().contains("sql_log_bin")));
    }

    @Test
    void restoresUniqueChecksAutoCommitAndForeignKeyChecksWhenCopyRowsFails() {
        FakeMysqlConnection fake = new FakeMysqlConnection(List.of("t1", "t2"), Set.of("t1"), true);

        SQLException failure = assertThrows(SQLException.class,
                () -> SchemaCloner.clone(fake.connection(), "orders_tpl", "orders_w1", Map.of("orders_tpl", "orders_w1")));

        assertEquals("insert failed", failure.getMessage());
        assertTrue(fake.events.contains("rollback"));
        assertTrue(fake.events.contains("autoCommit:true"));
        assertTrue(fake.events.contains("exec:SET SESSION UNIQUE_CHECKS = 1"));
        assertTrue(fake.events.contains("exec:SET SESSION FOREIGN_KEY_CHECKS = 1"));
    }

    @Test
    void skipsCopyRowsTransactionWhenAllTablesAreEmpty() throws SQLException {
        FakeMysqlConnection fake = new FakeMysqlConnection(List.of("t1", "t2"), Set.of(), false);

        SchemaCloner.clone(fake.connection(), "orders_tpl", "orders_w1", Map.of("orders_tpl", "orders_w1"));

        assertFalse(fake.events.contains("exec:SET SESSION UNIQUE_CHECKS = 0"));
        assertFalse(fake.events.contains("autoCommit:false"));
        assertTrue(fake.executed.stream().noneMatch(sql -> sql.startsWith("INSERT INTO")));
        assertTrue(fake.events.contains("exec:SET SESSION FOREIGN_KEY_CHECKS = 1"));
    }

    private static final class FakeMysqlConnection {
        private final List<String> tables;
        private final Set<String> nonEmpty;
        private final boolean failInsert;
        private final List<String> executed = new ArrayList<>();
        private final List<String> prepared = new ArrayList<>();
        private final List<String> events = new ArrayList<>();

        private FakeMysqlConnection(List<String> tables, Set<String> nonEmpty, boolean failInsert) {
            this.tables = tables;
            this.nonEmpty = nonEmpty;
            this.failInsert = failInsert;
        }

        Connection connection() {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "createStatement" -> createStatement();
                        case "prepareStatement" -> createPreparedStatement((String) args[0]);
                        case "setCatalog" -> {
                            events.add("catalog:" + args[0]);
                            yield null;
                        }
                        case "setAutoCommit" -> {
                            events.add("autoCommit:" + args[0]);
                            yield null;
                        }
                        case "commit" -> {
                            events.add("commit");
                            yield null;
                        }
                        case "rollback" -> {
                            events.add("rollback");
                            yield null;
                        }
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private Statement createStatement() {
            List<ResultSet> results = new ArrayList<>();
            int[] current = {-1};
            return (Statement) Proxy.newProxyInstance(
                    Statement.class.getClassLoader(),
                    new Class<?>[]{Statement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setEscapeProcessing", "close" -> null;
                        case "execute" -> {
                            String sql = (String) args[0];
                            executed.add(sql);
                            events.add("exec:" + sql);
                            if (failInsert && sql.startsWith("INSERT INTO")) {
                                throw new SQLException("insert failed");
                            }
                            results.clear();
                            current[0] = -1;
                            if (sql.startsWith("SHOW CREATE TABLE")) {
                                for (String part : sql.split(";\\n")) {
                                    String table = part.substring(part.lastIndexOf(".`") + 2, part.length() - 1);
                                    results.add(resultSet(List.of(List.of(
                                            table,
                                            "CREATE TABLE `" + table + "` (`id` int, CONSTRAINT `fk` FOREIGN KEY (`id`) REFERENCES `orders_tpl`.`p` (`id`))"))));
                                }
                                current[0] = 0;
                                yield true;
                            }
                            yield false;
                        }
                        case "getResultSet" -> results.get(current[0]);
                        case "getMoreResults" -> {
                            if (current[0] >= 0 && current[0] + 1 < results.size()) {
                                current[0]++;
                                yield true;
                            }
                            current[0] = -1;
                            yield false;
                        }
                        case "getUpdateCount" -> -1;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private PreparedStatement createPreparedStatement(String sql) {
            prepared.add(sql);
            List<String> bound = new ArrayList<>();
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setString" -> {
                            int idx = (Integer) args[0] - 1;
                            while (bound.size() <= idx) {
                                bound.add(null);
                            }
                            bound.set(idx, (String) args[1]);
                            yield null;
                        }
                        case "executeQuery" -> queryResult(sql, bound);
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private ResultSet queryResult(String sql, List<String> bound) {
            if (sql.contains("information_schema.ROUTINES")) {
                return resultSet(List.of());
            }
            if (sql.contains("information_schema.SCHEMATA")) {
                return resultSet(List.of(List.of("utf8mb4", "utf8mb4_0900_ai_ci")));
            }
            if (sql.contains("information_schema.TABLES")) {
                return resultSet(tables.stream().map(List::of).toList());
            }
            if (sql.contains("information_schema.COLUMNS")) {
                return resultSet(tables.stream().map(t -> List.of(t, "id")).toList());
            }
            if (sql.contains("LIMIT 1")) {
                return resultSet(bound.stream().filter(nonEmpty::contains).map(List::of).toList());
            }
            if (sql.contains("information_schema.VIEWS") || sql.contains("information_schema.TRIGGERS")) {
                return resultSet(List.of());
            }
            throw new IllegalArgumentException("Unexpected query: " + sql);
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
