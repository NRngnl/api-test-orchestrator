package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.service.WorkerDatabases;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;
import io.vtz.apitest.testsupport.LiveMysql;
import io.vtz.apitest.testsupport.WorkerDatabaseFixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledIfEnvironmentVariable(named = LiveMysql.URL_VARIABLE, matches = ".+")
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class ConcurrentProvisionLiveTest {
    private static final int WORKERS = 6;
    private static final long BOUND_SECONDS = 240;

    @TempDir
    Path directory;

    private final LiveMysql mysql = new LiveMysql();
    private String orders;
    private String billing;
    private List<LogicalDatabase> databases;

    @BeforeEach
    void prepareSources() throws IOException, SQLException {
        orders = mysql.name("orders");
        billing = mysql.name("billing");
        String loads = mysql.name("loads");
        mysql.execute("CREATE DATABASE `" + loads + "`");
        mysql.execute("CREATE TABLE `" + loads + "`.loads (logical_name VARCHAR(64) NOT NULL)");
        Path ordersSources = WorkerDatabaseFixtures.directory(directory, "orders",
                "01_schema.sql", WorkerDatabaseFixtures.SCHEMA,
                "02_seed.sql", WorkerDatabaseFixtures.SEED + "INSERT INTO `" + loads + "`.loads VALUES ('orders');\n");
        Path billingSources = WorkerDatabaseFixtures.directory(directory, "billing",
                "01.sql", "CREATE TABLE invoices (id INT AUTO_INCREMENT PRIMARY KEY, total DECIMAL(10,2) NOT NULL);\n"
                        + "INSERT INTO invoices (total) VALUES (10.50), (20.25);\n"
                        + "INSERT INTO `" + loads + "`.loads VALUES ('billing');\n");
        databases = List.of(new LogicalDatabase(orders, List.of(ordersSources)),
                new LogicalDatabase(billing, List.of(billingSources)));
    }

    @AfterEach
    void dropEverything() throws SQLException {
        mysql.close();
    }

    @Test
    void workersStartingTogetherLoadEachTemplateOnceAndGetIdenticalCopies() throws Exception {
        runTogether(WORKERS);

        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + mysql.name("loads") + "`.loads WHERE logical_name = 'orders'"));
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + mysql.name("loads") + "`.loads WHERE logical_name = 'billing'"));
        for (int worker = 1; worker <= WORKERS; worker++) {
            assertEquals(counts(orders + "_tpl", "customers", "items", "zero_ids"),
                    counts(orders + "_w" + worker, "customers", "items", "zero_ids"));
            assertEquals(counts(billing + "_tpl", "invoices"), counts(billing + "_w" + worker, "invoices"));
        }
    }

    @Test
    void workersStartingTogetherAgainAfterwardsReuseTheTemplate() throws Exception {
        runTogether(WORKERS);

        runTogether(WORKERS);

        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + mysql.name("loads") + "`.loads WHERE logical_name = 'orders'"));
        assertEquals("2", counts(billing + "_w3", "invoices").getFirst());
    }

    private void runTogether(int workers) throws InterruptedException, ExecutionException, TimeoutException {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(workers)) {
            List<Future<?>> results = new ArrayList<>();
            for (int worker = 1; worker <= workers; worker++) {
                int number = worker;
                results.add(executor.submit(() -> {
                    start.await();
                    DatabaseNames names = new DatabaseNames(List.of(orders, billing), number);
                    try (WorkerDatabases workerDatabases = new WorkerDatabases(
                            new MysqlWorkerDatabases(LiveMysql.target()), names, databases)) {
                        workerDatabases.prepare();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(BOUND_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    private List<String> counts(String schema, String... tables) throws SQLException {
        List<String> counts = new ArrayList<>();
        for (String table : tables) {
            counts.add(mysql.value("SELECT COUNT(*) FROM `" + schema + "`.`" + table + "`"));
        }
        return counts;
    }
}
