package io.vtz.apitest.infrastructure.db;

import com.zaxxer.hikari.HikariConfig;
import io.vtz.apitest.domain.db.DatabaseTarget;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class JdbcDatabaseGatewayTest {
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
        ResultSet resultSet = (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMetaData" -> metaData;
                    case "next" -> ++rowIndex[0] < data.length;
                    case "getObject" -> data[rowIndex[0]][((Integer) args[0]) - 1];
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        List<Map<String, Object>> rows = JdbcDatabaseGateway.readRows(resultSet);

        assertEquals(2, labelCalls.get());
        assertEquals(List.of(
                Map.of("id", 1, "name", "first"),
                Map.of("id", 2, "name", "second"),
                Map.of("id", 3, "name", "third")), rows);
    }
}
