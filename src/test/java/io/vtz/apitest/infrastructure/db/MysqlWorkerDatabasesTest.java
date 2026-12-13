package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.service.WorkerDatabases;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.db.LogicalDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
class MysqlWorkerDatabasesTest {
    private static final String STUB_URL_PREFIX = "jdbc:atoworkerstub:";
    private static final Map<String, FakeMysqlServer> SERVERS = new ConcurrentHashMap<>();

    static {
        try {
            DriverManager.registerDriver(new StubDriver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @TempDir
    Path directory;

    @Test
    void concurrentProvisionAcrossMultipleDatabasesSharesOneLockConnectionAndReleasesAllLocksOnClose() throws IOException {
        FakeMysqlServer server = new FakeMysqlServer();
        String url = register(server);
        try {
            List<LogicalDatabase> databases = List.of(
                    logicalDatabase("orders"),
                    logicalDatabase("billing"),
                    logicalDatabase("inventory"));
            DatabaseNames names = new DatabaseNames(List.of("orders", "billing", "inventory"), 1);

            try (WorkerDatabases worker = new WorkerDatabases(
                    new MysqlWorkerDatabases(new DatabaseTarget(url, "setup", null)), names, databases)) {
                worker.prepare();

                assertEquals(1, server.openConnections.size());
                assertEquals(1, server.workerLockConnectionIds.size());
                assertEquals(1, server.waitTimeoutCalls.get());
                assertEquals(3, server.heldLocksByName.size());
                assertTrue(server.heldLocksByName.values().stream()
                        .allMatch(owner -> owner.equals(server.workerLockConnectionIds.iterator().next())));

                try (WorkerDatabases contender = new WorkerDatabases(
                        new MysqlWorkerDatabases(new DatabaseTarget(url, "setup", null)),
                        new DatabaseNames(List.of("orders"), 1),
                        List.of(databases.getFirst()))) {
                    IllegalStateException failure = assertThrows(IllegalStateException.class, contender::prepare);
                    assertTrue(failure.getMessage().contains("orders_w1"), failure.getMessage());
                }
                assertEquals(1, server.openConnections.size());
            }

            assertEquals(0, server.openConnections.size());
            assertEquals(0, server.heldLocksByName.size());

            try (WorkerDatabases nextWorker = new WorkerDatabases(
                    new MysqlWorkerDatabases(new DatabaseTarget(url, "setup", null)), names, databases)) {
                nextWorker.prepare();
                assertEquals(1, server.openConnections.size());
                assertEquals(3, server.heldLocksByName.size());
            }
            assertEquals(0, server.openConnections.size());
        } finally {
            SERVERS.remove(url);
        }
    }

    @Test
    void dropReleasesEachWorkerLockIndividuallyAndClosesSharedConnectionWhenLastLockIsReleased() throws IOException {
        FakeMysqlServer server = new FakeMysqlServer();
        String url = register(server);
        try {
            List<LogicalDatabase> databases = List.of(
                    logicalDatabase("orders"),
                    logicalDatabase("billing"));
            DatabaseNames names = new DatabaseNames(List.of("orders", "billing"), 2);

            try (MysqlWorkerDatabases port = new MysqlWorkerDatabases(new DatabaseTarget(url, "setup", null))) {
                new WorkerDatabases(port, names, databases).prepare();

                assertEquals(1, server.openConnections.size());
                assertEquals(2, server.heldLocksByName.size());
                server.droppedDatabases.clear();

                port.drop("orders_w2");
                assertEquals(1, server.openConnections.size());
                assertEquals(1, server.heldLocksByName.size());
                assertEquals(1, server.droppedDatabases.size());
                assertTrue(server.droppedDatabases.contains("`orders_w2`"));

                port.drop("billing_w2");
                assertEquals(0, server.openConnections.size());
                assertEquals(0, server.heldLocksByName.size());
                assertTrue(server.droppedDatabases.contains("`billing_w2`"));
            }
        } finally {
            SERVERS.remove(url);
        }
    }

    private LogicalDatabase logicalDatabase(String name) throws IOException {
        Path sql = Files.writeString(directory.resolve(name + ".sql"),
                "CREATE TABLE t (id INT PRIMARY KEY);\n");
        return new LogicalDatabase(name, List.of(sql));
    }

    private static String register(FakeMysqlServer server) {
        String url = STUB_URL_PREFIX + UUID.randomUUID();
        SERVERS.put(url, server);
        return url;
    }

    private static final class FakeMysqlServer {
        final AtomicInteger connectionSequence = new AtomicInteger();
        final AtomicInteger waitTimeoutCalls = new AtomicInteger();
        final Set<Integer> openConnections = ConcurrentHashMap.newKeySet();
        final Set<Integer> workerLockConnectionIds = ConcurrentHashMap.newKeySet();
        final Map<String, Integer> heldLocksByName = new ConcurrentHashMap<>();
        final Map<String, String> templateHashes = new ConcurrentHashMap<>();
        final Set<String> droppedDatabases = ConcurrentHashMap.newKeySet();

        Connection newConnection() {
            int connectionId = connectionSequence.incrementAndGet();
            openConnections.add(connectionId);
            boolean[] closed = {false};
            String[] catalog = {""};
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "createStatement" -> createStatement(connectionId);
                        case "prepareStatement" -> createPreparedStatement(connectionId, (String) args[0], catalog);
                        case "setCatalog" -> {
                            catalog[0] = (String) args[0];
                            yield null;
                        }
                        case "setAutoCommit", "commit", "rollback" -> null;
                        case "isClosed" -> closed[0];
                        case "close" -> {
                            if (!closed[0]) {
                                closed[0] = true;
                                openConnections.remove(connectionId);
                                releaseAllLocksOwnedBy(connectionId);
                            }
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private synchronized boolean tryAcquireLock(int connectionId, String lockName) {
            Integer owner = heldLocksByName.get(lockName);
            if (owner != null && owner != connectionId) {
                return false;
            }
            heldLocksByName.put(lockName, connectionId);
            if (lockName.startsWith("ato:w:")) {
                workerLockConnectionIds.add(connectionId);
            }
            return true;
        }

        private synchronized void releaseLock(int connectionId, String lockName) {
            Integer owner = heldLocksByName.get(lockName);
            if (owner != null && owner == connectionId) {
                heldLocksByName.remove(lockName);
            }
        }

        private synchronized void releaseAllLocksOwnedBy(int connectionId) {
            heldLocksByName.entrySet().removeIf(entry -> entry.getValue() == connectionId);
        }

        private Statement createStatement(int connectionId) {
            return (Statement) Proxy.newProxyInstance(
                    Statement.class.getClassLoader(),
                    new Class<?>[]{Statement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setEscapeProcessing", "close" -> null;
                        case "execute" -> {
                            String sql = (String) args[0];
                            if (sql.equals("SET SESSION wait_timeout = 31536000")) {
                                waitTimeoutCalls.incrementAndGet();
                            }
                            if (sql.startsWith("DROP DATABASE IF EXISTS ")) {
                                droppedDatabases.add(sql.substring("DROP DATABASE IF EXISTS ".length()).trim());
                            }
                            yield false;
                        }
                        case "getMoreResults" -> false;
                        case "getUpdateCount" -> -1;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private PreparedStatement createPreparedStatement(int connectionId, String sql, String[] catalog) {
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
                        case "executeQuery" -> query(connectionId, sql, bound, catalog[0]);
                        case "executeUpdate" -> {
                            if (sql.startsWith("DELETE FROM ")) {
                                templateHashes.remove(bound.getFirst());
                            } else if (sql.startsWith("INSERT INTO ")) {
                                templateHashes.put(bound.get(0), bound.get(1));
                            }
                            yield 1;
                        }
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private ResultSet query(int connectionId, String sql, List<String> bound, String currentCatalog) {
            if (sql.startsWith("SELECT GET_LOCK(")) {
                return resultSet(List.of(List.of(tryAcquireLock(connectionId, bound.getFirst()) ? "1" : "0")));
            }
            if (sql.startsWith("SELECT RELEASE_LOCK(")) {
                releaseLock(connectionId, bound.getFirst());
                return resultSet(List.of(List.of("1")));
            }
            if (sql.contains("SELECT source_hash FROM ")) {
                String hash = templateHashes.get(bound.getFirst());
                return resultSet(hash == null ? List.of() : List.of(List.of(hash)));
            }
            if (sql.contains("SELECT 1 FROM information_schema.SCHEMATA")) {
                return resultSet(templateHashes.containsKey(bound.getFirst()) ? List.of(List.of("1")) : List.of());
            }
            if (sql.contains("SELECT DEFAULT_CHARACTER_SET_NAME")) {
                return resultSet(List.of(List.of("utf8mb4", "utf8mb4_0900_ai_ci")));
            }
            if (sql.equals("SELECT DATABASE()")) {
                return resultSet(List.of(List.of(currentCatalog)));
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

    private static final class StubDriver implements Driver {
        @Override
        public Connection connect(String url, Properties info) {
            if (!acceptsURL(url)) {
                return null;
            }
            FakeMysqlServer server = SERVERS.get(url);
            return server == null ? null : server.newConnection();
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
