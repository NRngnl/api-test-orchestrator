package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.service.WorkerDatabases;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;
import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import io.vtz.apitest.interfaces.facade.ApiTestOrchestrator;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

@EnabledIfEnvironmentVariable(named = LiveMysql.URL_VARIABLE, matches = ".+")
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class WorkerIsolationLiveTest {
    @TempDir
    Path directory;

    private final LiveMysql mysql = new LiveMysql();
    private String logical;
    private LogicalDatabase database;

    @BeforeEach
    void provisionTwoWorkers() throws IOException {
        logical = mysql.name("orders");
        database = new LogicalDatabase(logical, List.of(WorkerDatabaseFixtures.ordersDirectory(directory, "orders")));
        provision(1);
        provision(2);
    }

    @AfterEach
    void dropEverything() throws SQLException {
        mysql.close();
    }

    @Test
    void twoWorkersTruncateTheirOwnTablesWithoutTouchingEachOther() throws SQLException {
        try (ApiTestOrchestrator first = new ApiTestOrchestrator(config(), 1);
             ApiTestOrchestrator second = new ApiTestOrchestrator(config(), 2)) {
            first.db("orders").truncateTable("items");
            first.db("orders").truncateTable("zero_ids");

            assertEquals("0", count(logical + "_w1", "items"));
            assertEquals("3", count(logical + "_w2", "items"));
            assertEquals("3", count(logical + "_tpl", "items"));

            second.db("orders").truncateTable("audit");
            second.db("orders").insertSafe("customers", Map.of("name", "Only In Two"));

            assertEquals("3", count(logical + "_w2", "customers"));
            assertEquals("2", count(logical + "_w1", "customers"));
            assertEquals("2", count(logical + "_tpl", "customers"));
        }
    }

    @Test
    void facadeTargetsAndDbNameUseTheWorkerDatabase() {
        try (ApiTestOrchestrator first = new ApiTestOrchestrator(config(), 1);
             ApiTestOrchestrator second = new ApiTestOrchestrator(config(), 2)) {
            assertEquals(logical + "_w1", first.dbName(logical));
            assertEquals(logical + "_w2", second.dbName(logical));
            assertEquals(logical + "_w1", first.db("orders").query("SELECT DATABASE() AS name").getFirst().get("name"));
            assertEquals(logical + "_w2", second.db("orders").query("SELECT DATABASE() AS name").getFirst().get("name"));
        }
    }

    @Test
    void rawSqlQualifiedWithTheLogicalNameRunsAgainstTheWorkersDatabase() throws SQLException {
        try (ApiTestOrchestrator first = new ApiTestOrchestrator(config(), 1);
             ApiTestOrchestrator second = new ApiTestOrchestrator(config(), 2)) {
            first.db("orders").execute("DELETE FROM " + logical + ".items WHERE label = 'widget'");
            first.db("orders").execute("INSERT INTO `" + logical + "`.audit (note) VALUES ('orders." + logical + "')");

            assertEquals(2L, first.db("orders").query("SELECT COUNT(*) AS n FROM " + logical + ".items").getFirst().get("n"));
            assertEquals(3L, second.db("orders").query("SELECT COUNT(*) AS n FROM " + logical + ".items").getFirst().get("n"));
            assertEquals("orders." + logical, mysql.value("SELECT note FROM `" + logical + "_w1`.audit WHERE note LIKE 'orders.%'"));
            assertEquals("0", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w2`.audit WHERE note LIKE 'orders.%'"));
            assertEquals("0", mysql.value("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = '" + logical + "'"));
        }
    }

    @Test
    void dropRemovesOnlyTheNamedWorkersDatabases() throws SQLException {
        provision(10);

        drop(1);

        assertEquals(List.of(logical + "_tpl", logical + "_w10", logical + "_w2"), mysql.databases());
    }

    @Test
    void droppingWorkerDatabasesThatDoNotExistIsNotAnError() {
        assertDoesNotThrow(() -> drop(7));
    }

    private FrameworkConfig config() {
        FrameworkConfig config = new FrameworkConfig();
        config.databases.put(logical, new io.vtz.apitest.infrastructure.config.WorkerDatabaseSettings.Source());
        FrameworkConfig.DatabaseSettings orders = new FrameworkConfig.DatabaseSettings();
        orders.jdbcUrl = mysql.jdbcUrl(logical);
        orders.username = LiveMysql.target().username();
        orders.password = LiveMysql.target().password();
        config.database.targets.put("orders", orders);
        return config;
    }

    private void provision(int worker) {
        try (WorkerDatabases workerDatabases = workerDatabases(worker)) {
            workerDatabases.prepare();
        }
    }

    private void drop(int worker) {
        try (WorkerDatabases workerDatabases = workerDatabases(worker)) {
            workerDatabases.drop();
        }
    }

    private WorkerDatabases workerDatabases(int worker) {
        DatabaseNames names = new DatabaseNames(List.of(logical), worker);
        return new WorkerDatabases(new MysqlWorkerDatabases(LiveMysql.target()), names, List.of(database));
    }

    private String count(String schema, String table) throws SQLException {
        return mysql.value("SELECT COUNT(*) FROM `" + schema + "`.`" + table + "`");
    }
}
