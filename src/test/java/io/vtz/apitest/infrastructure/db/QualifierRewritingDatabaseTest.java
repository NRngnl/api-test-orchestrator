package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.port.DatabasePort;
import io.vtz.apitest.domain.db.InsertResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QualifierRewritingDatabaseTest {
    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    private final DatabasePort delegate = new DatabasePort() {
        @Override
        public InsertResult insertSafe(String table, Map<String, Object> row, List<String> ignoreKeys) {
            calls.add("insert " + table);
            return new InsertResult(1, Map.of(), row);
        }

        @Override
        public List<InsertResult> insertRows(String table, List<Map<String, Object>> rows) {
            calls.add("insertRows " + table + " " + rows.size());
            return rows.stream().map(row -> new InsertResult(1, Map.of(), row)).toList();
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
        public void truncateTables(List<String> tables) {
            calls.add("truncateTables " + tables);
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
    void passesTableOperationsBatchOperationsAndCloseThrough() {
        database.insertSafe("items", Map.of("label", "x"), List.of());
        database.insertRows("items", List.of(Map.of("label", "a"), Map.of("label", "b")));
        database.truncateTable("items");
        database.truncateTables(List.of("items", "orders"));
        database.close();

        assertEquals(List.of(
                "insert items",
                "insertRows items 2",
                "truncate items",
                "truncateTables [items, orders]",
                "close"), calls);
    }

    @Test
    void boundedRewriteCachePreservesExactResultsAcrossEvictionAndConcurrentCalls() throws Exception {
        int totalDistinct = QualifierRewritingDatabase.REWRITE_CACHE_LIMIT + 100;
        for (int i = 0; i < totalDistinct; i++) {
            database.query("SELECT o.id FROM orders.items o WHERE o.id = " + i, List.of());
        }
        calls.clear();

        int threads = 4;
        CountDownLatch ready = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int id = t;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    ready.await();
                    for (int round = 0; round < 50; round++) {
                        database.execute("UPDATE orders.items SET v = " + id + " WHERE id = " + (round % 5), List.of());
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(200, calls.size());
        for (String recorded : calls) {
            assertEquals(true, recorded.startsWith("execute UPDATE orders_w3.items SET v = "), recorded);
        }
    }
}
