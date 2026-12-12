package io.vtz.apitest.infrastructure.db;

import com.zaxxer.hikari.HikariConfig;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.db.InsertResult;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdbcDatabaseGatewayTest {
    private static final String STUB_URL_PREFIX = "jdbc:atostub:";
    private static final Map<String, StubDatabase> STUB_DATABASES = new ConcurrentHashMap<>();

    static {
        try {
            DriverManager.registerDriver(new StubDriver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Test
    void mysqlTargetConfiguresConnectorPerformancePropertiesAndPoolSize() {
        HikariConfig config = JdbcDatabaseGateway.createConfig(
                new DatabaseTarget("jdbc:mysql://127.0.0.1:3306/app", "root", "pw"));
        Properties props = config.getDataSourceProperties();

        assertEquals(8, config.getMaximumPoolSize());
        assertEquals(0, config.getMinimumIdle());
        assertEquals("true", props.getProperty("cachePrepStmts"));
        assertEquals("250", props.getProperty("prepStmtCacheSize"));
        assertEquals("2048", props.getProperty("prepStmtCacheSqlLimit"));
        assertEquals("true", props.getProperty("elideSetAutoCommits"));
        assertEquals("false", props.getProperty("maintainTimeStats"));
        assertEquals("true", props.getProperty("useLocalSessionState"));
        assertEquals("true", props.getProperty("cacheServerConfiguration"));
        assertEquals("true", props.getProperty("cacheResultSetMetadata"));
        assertEquals("true", props.getProperty("rewriteBatchedStatements"));
        assertEquals("false", props.getProperty("alwaysSendSetIsolation"));
        assertEquals("false", props.getProperty("enableQueryTimeouts"));
        assertNull(props.getProperty("useServerPrepStmts"));
    }

    @Test
    void nonMysqlTargetKeepsPoolSizingWithoutMysqlProperties() {
        HikariConfig config = JdbcDatabaseGateway.createConfig(
                new DatabaseTarget("jdbc:postgresql://127.0.0.1:5432/app", "user", "pw"));
        Properties props = config.getDataSourceProperties();

        assertEquals(8, config.getMaximumPoolSize());
        assertEquals(0, config.getMinimumIdle());
        assertNull(props.getProperty("cachePrepStmts"));
        assertNull(props.getProperty("elideSetAutoCommits"));
        assertNull(props.getProperty("rewriteBatchedStatements"));
        assertNull(props.getProperty("useLocalSessionState"));
    }

    @Test
    void readRowsReadsColumnLabelsOnceAcrossMultipleRows() throws SQLException {
        String[] labels = {"id", "name"};
        Object[][] data = {
                {1, "first"},
                {2, "second"},
                {3, "third"}
        };
        AtomicInteger labelCalls = new AtomicInteger();
        ResultSet resultSet = resultSetProxy(labels, data, labelCalls);

        List<Map<String, Object>> rows = JdbcDatabaseGateway.readRows(resultSet);

        assertEquals(2, labelCalls.get());
        assertEquals(List.of(
                Map.of("id", 1, "name", "first"),
                Map.of("id", 2, "name", "second"),
                Map.of("id", 3, "name", "third")), rows);
    }

    @Test
    void readRowsHandlesEmptyAndSingleRowWithoutRedundantMetadataReads() throws SQLException {
        AtomicInteger emptyMetaCalls = new AtomicInteger();
        ResultSet empty = (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "next" -> false;
                    case "getMetaData" -> {
                        emptyMetaCalls.incrementAndGet();
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        assertTrue(JdbcDatabaseGateway.readRows(empty).isEmpty());
        assertEquals(0, emptyMetaCalls.get());

        AtomicInteger singleLabelCalls = new AtomicInteger();
        ResultSet single = resultSetProxy(new String[]{"id", "status"}, new Object[][]{{42, "OPEN"}}, singleLabelCalls);

        List<Map<String, Object>> rows = JdbcDatabaseGateway.readRows(single);

        assertEquals(2, singleLabelCalls.get());
        assertEquals(List.of(Map.of("id", 42, "status", "OPEN")), rows);
    }

    @Test
    void insertRowsBatchesMatchingColumnRowsOnOneConnectionAndReturnsGeneratedKeys() {
        StubDatabase stub = new StubDatabase();
        String url = registerStub(stub);
        try (JdbcDatabaseGateway gateway = new JdbcDatabaseGateway(new DatabaseTarget(url, "u", "p"))) {
            Map<String, Object> first = orderedMap("name", "alice", "status", "OPEN");
            Map<String, Object> second = orderedMap("status", "CLOSED", "name", "bob");
            Map<String, Object> third = orderedMap("name", "carol", "status", "OPEN");

            List<InsertResult> results = gateway.insertRows("orders", List.of(first, second, third));

            assertEquals(1, stub.connectionIdsUsed.size());
            assertEquals(1, stub.preparedSqls.size());
            assertEquals("INSERT INTO orders (name, status) VALUES (?, ?)", stub.preparedSqls.getFirst());
            assertEquals(1, stub.executeBatchCalls.get());
            assertEquals(List.of(
                    List.of("alice", "OPEN"),
                    List.of("bob", "CLOSED"),
                    List.of("carol", "OPEN")), stub.batchedParams);
            assertEquals(3, results.size());
            assertEquals(101L, results.get(0).generatedKeys().get("GENERATED_KEY"));
            assertEquals(102L, results.get(1).generatedKeys().get("GENERATED_KEY"));
            assertEquals(103L, results.get(2).generatedKeys().get("GENERATED_KEY"));
            assertEquals("bob", results.get(1).row().get("name"));
        } finally {
            STUB_DATABASES.remove(url);
        }
    }

    @Test
    void insertRowsHandlesMixedColumnSetsOnOneConnectionAndRejectsUnsafeIdentifiersBeforeExecuting() {
        StubDatabase stub = new StubDatabase();
        String url = registerStub(stub);
        try (JdbcDatabaseGateway gateway = new JdbcDatabaseGateway(new DatabaseTarget(url, "u", "p"))) {
            List<InsertResult> results = gateway.insertRows("orders", List.of(
                    orderedMap("name", "a"),
                    orderedMap("name", "b", "priority", 5)));

            assertEquals(1, stub.connectionIdsUsed.size());
            assertEquals(List.of(
                    "INSERT INTO orders (name) VALUES (?)",
                    "INSERT INTO orders (name, priority) VALUES (?, ?)"), stub.preparedSqls);
            assertEquals(2, stub.executeBatchCalls.get());
            assertEquals(2, results.size());

            int batchesBefore = stub.executeBatchCalls.get();
            assertThrows(IllegalArgumentException.class, () -> gateway.insertRows("orders", List.of(
                    orderedMap("name", "safe"),
                    orderedMap("bad;col", "unsafe"))));
            assertEquals(batchesBefore, stub.executeBatchCalls.get());
        } finally {
            STUB_DATABASES.remove(url);
        }
    }

    @Test
    void truncateTablesBatchesOnOneConnectionAndValidatesAllTableNamesFirst() {
        StubDatabase stub = new StubDatabase();
        String url = registerStub(stub);
        try (JdbcDatabaseGateway gateway = new JdbcDatabaseGateway(new DatabaseTarget(url, "u", "p"))) {
            gateway.truncateTables(List.of("orders", "order_items", "audit_logs"));

            assertEquals(1, stub.connectionIdsUsed.size());
            assertEquals(1, stub.executeBatchCalls.get());
            assertEquals(List.of(
                    "TRUNCATE TABLE orders",
                    "TRUNCATE TABLE order_items",
                    "TRUNCATE TABLE audit_logs"), stub.statementBatchSqls);

            int batchesBefore = stub.executeBatchCalls.get();
            assertThrows(IllegalArgumentException.class, () ->
                    gateway.truncateTables(List.of("orders", "bad;table")));
            assertEquals(batchesBefore, stub.executeBatchCalls.get());
        } finally {
            STUB_DATABASES.remove(url);
        }
    }

    private static Map<String, Object> orderedMap(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static String registerStub(StubDatabase stub) {
        String url = STUB_URL_PREFIX + UUID.randomUUID();
        STUB_DATABASES.put(url, stub);
        return url;
    }

    private static ResultSet resultSetProxy(String[] labels, Object[][] data, AtomicInteger labelCalls) {
        ResultSetMetaData metaData = (ResultSetMetaData) Proxy.newProxyInstance(
                ResultSetMetaData.class.getClassLoader(),
                new Class<?>[]{ResultSetMetaData.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getColumnCount" -> labels.length;
                    case "getColumnLabel" -> {
                        labelCalls.incrementAndGet();
                        yield labels[((Integer) args[0]) - 1];
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        int[] rowIndex = {-1};
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMetaData" -> metaData;
                    case "next" -> ++rowIndex[0] < data.length;
                    case "getObject" -> data[rowIndex[0]][((Integer) args[0]) - 1];
                    case "close" -> null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class StubDatabase {
        final AtomicInteger connectionsOpened = new AtomicInteger();
        final AtomicInteger executeBatchCalls = new AtomicInteger();
        final AtomicInteger keySequence = new AtomicInteger(100);
        final Set<Integer> connectionIdsUsed = ConcurrentHashMap.newKeySet();
        final List<String> preparedSqls = new ArrayList<>();
        final List<List<Object>> batchedParams = new ArrayList<>();
        final List<String> statementBatchSqls = new ArrayList<>();

        Connection newConnection() {
            int connectionId = connectionsOpened.incrementAndGet();
            boolean[] closed = {false};
            boolean[] autoCommit = {true};
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "isClosed" -> closed[0];
                        case "close" -> {
                            closed[0] = true;
                            yield null;
                        }
                        case "isValid" -> !closed[0];
                        case "getAutoCommit" -> autoCommit[0];
                        case "setAutoCommit" -> {
                            autoCommit[0] = (Boolean) args[0];
                            yield null;
                        }
                        case "getTransactionIsolation" -> Connection.TRANSACTION_REPEATABLE_READ;
                        case "setTransactionIsolation", "setReadOnly", "setNetworkTimeout", "clearWarnings", "commit", "rollback" -> null;
                        case "isReadOnly" -> false;
                        case "getNetworkTimeout" -> 0;
                        case "prepareStatement" -> {
                            connectionIdsUsed.add(connectionId);
                            yield newPreparedStatement((String) args[0]);
                        }
                        case "createStatement" -> {
                            connectionIdsUsed.add(connectionId);
                            yield newStatement();
                        }
                        case "unwrap" -> proxy;
                        case "isWrapperFor" -> false;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private PreparedStatement newPreparedStatement(String sql) {
            preparedSqls.add(sql);
            List<Object> currentParams = new ArrayList<>();
            int[] batchSize = {0};
            List<Long> generatedIds = new ArrayList<>();
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setObject", "setDate", "setTimestamp" -> {
                            int idx = (Integer) args[0] - 1;
                            while (currentParams.size() <= idx) {
                                currentParams.add(null);
                            }
                            currentParams.set(idx, args[1]);
                            yield null;
                        }
                        case "addBatch" -> {
                            batchedParams.add(new ArrayList<>(currentParams));
                            currentParams.clear();
                            batchSize[0]++;
                            yield null;
                        }
                        case "executeBatch" -> {
                            executeBatchCalls.incrementAndGet();
                            int[] counts = new int[batchSize[0]];
                            generatedIds.clear();
                            for (int i = 0; i < batchSize[0]; i++) {
                                counts[i] = Statement.SUCCESS_NO_INFO;
                                generatedIds.add((long) keySequence.incrementAndGet());
                            }
                            batchSize[0] = 0;
                            yield counts;
                        }
                        case "executeUpdate" -> {
                            generatedIds.clear();
                            generatedIds.add((long) keySequence.incrementAndGet());
                            yield 1;
                        }
                        case "getGeneratedKeys" -> {
                            Object[][] rows = new Object[generatedIds.size()][1];
                            for (int i = 0; i < generatedIds.size(); i++) {
                                rows[i][0] = generatedIds.get(i);
                            }
                            yield resultSetProxy(new String[]{"GENERATED_KEY"}, rows, new AtomicInteger());
                        }
                        case "close", "setQueryTimeout", "clearWarnings" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private Statement newStatement() {
            int[] batchCount = {0};
            return (Statement) Proxy.newProxyInstance(
                    Statement.class.getClassLoader(),
                    new Class<?>[]{Statement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "addBatch" -> {
                            statementBatchSqls.add((String) args[0]);
                            batchCount[0]++;
                            yield null;
                        }
                        case "executeBatch" -> {
                            executeBatchCalls.incrementAndGet();
                            int[] counts = new int[batchCount[0]];
                            batchCount[0] = 0;
                            yield counts;
                        }
                        case "close", "setQueryTimeout", "clearWarnings" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    private static final class StubDriver implements Driver {
        @Override
        public Connection connect(String url, Properties info) {
            if (!acceptsURL(url)) {
                return null;
            }
            StubDatabase stub = STUB_DATABASES.get(url);
            return stub == null ? null : stub.newConnection();
        }

        @Override
        public boolean acceptsURL(String url) {
            return url != null && url.startsWith(STUB_URL_PREFIX);
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }
    }
}
