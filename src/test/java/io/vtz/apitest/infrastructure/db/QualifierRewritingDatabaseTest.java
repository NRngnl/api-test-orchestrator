package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.port.DatabasePort;
import io.vtz.apitest.domain.db.InsertResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QualifierRewritingDatabaseTest {
    private final List<String> calls = new ArrayList<>();
    private final DatabasePort delegate = new DatabasePort() {
        @Override
        public InsertResult insertSafe(String table, Map<String, Object> row, List<String> ignoreKeys) {
            calls.add("insert " + table);
            return new InsertResult(1, Map.of(), row);
        }

        @Override
        public int execute(String sql, List<Object> params) {
            calls.add("execute " + sql + " " + params);
            return 1;
        }

        @Override
        public List<Map<String, Object>> query(String sql, List<Object> params) {
            calls.add("query " + sql + " " + params);
            return List.of();
        }

        @Override
        public void truncateTable(String table) {
            calls.add("truncate " + table);
        }

        @Override
        public void close() {
            calls.add("close");
        }
    };
    private final DatabasePort database = new QualifierRewritingDatabase(delegate,
            Map.of("orders", "orders_w3", "billing", "billing_w3"));

    @Test
    void rewritesConfiguredLogicalQualifiersInRawQueriesAndUpdates() {
        database.query("SELECT * FROM orders.items JOIN `billing`.invoices ON 1 = ?", List.of(1));
        database.execute("DELETE FROM orders.items WHERE label = 'orders.items'", List.of());

        assertEquals(List.of(
                "query SELECT * FROM orders_w3.items JOIN `billing_w3`.invoices ON 1 = ? [1]",
                "execute DELETE FROM orders_w3.items WHERE label = 'orders.items' []"), calls);
    }

    @Test
    void leavesOtherDatabasesAndUnqualifiedSqlAlone() {
        database.query("SELECT * FROM other.items, items, performance_schema.threads", List.of());

        assertEquals(List.of("query SELECT * FROM other.items, items, performance_schema.threads []"), calls);
    }

    @Test
    void passesTableOperationsAndCloseThrough() {
        database.insertSafe("items", Map.of("label", "x"), List.of());
        database.truncateTable("items");
        database.close();

        assertEquals(List.of("insert items", "truncate items", "close"), calls);
    }
}
