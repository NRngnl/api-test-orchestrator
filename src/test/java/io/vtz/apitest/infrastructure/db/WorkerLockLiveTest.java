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
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = LiveMysql.URL_VARIABLE, matches = ".+")
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class WorkerLockLiveTest {
    @TempDir
    Path directory;

    private final LiveMysql mysql = new LiveMysql();
    private String logical;
    private LogicalDatabase database;

    @BeforeEach
    void createSources() throws IOException {
        logical = mysql.name("orders");
        database = new LogicalDatabase(logical, List.of(WorkerDatabaseFixtures.ordersDirectory(directory, "orders")));
    }

    @AfterEach
    void dropEverything() throws SQLException {
        mysql.close();
    }

    @Test
    void aSecondProcessOnTheSameWorkerNumberFailsAndLeavesTheFirstRunsDataAlone() throws SQLException {
        try (WorkerDatabases first = workerDatabases(1)) {
            first.prepare();
            mysql.execute("INSERT INTO `" + logical + "_w1`.customers (id, name) VALUES (100, 'in use')");

            IllegalStateException failure = assertThrows(IllegalStateException.class, () -> {
                try (WorkerDatabases second = workerDatabases(1)) {
                    second.prepare();
                }
            });

            assertTrue(failure.getMessage().contains(logical + "_w1"), failure.getMessage());
            assertTrue(failure.getMessage().contains("--worker"), failure.getMessage());
            assertEquals("in use", mysql.value("SELECT name FROM `" + logical + "_w1`.customers WHERE id = 100"));
        }
    }

    @Test
    void theWorkerNumberIsFreeAgainOnceTheFirstRunEnds() throws SQLException {
        try (WorkerDatabases first = workerDatabases(1)) {
            first.prepare();
        }

        assertDoesNotThrow(() -> {
            try (WorkerDatabases second = workerDatabases(1)) {
                second.prepare();
            }
        });
        assertEquals(List.of(logical + "_tpl", logical + "_w1"), mysql.databases());
    }

    @Test
    void differentWorkerNumbersRunSideBySide() throws SQLException {
        try (WorkerDatabases one = workerDatabases(1); WorkerDatabases two = workerDatabases(2)) {
            one.prepare();
            two.prepare();
        }

        assertEquals(List.of(logical + "_tpl", logical + "_w1", logical + "_w2"), mysql.databases());
    }

    @Test
    void dropRefusesToRemoveDatabasesAnotherProcessIsUsing() throws SQLException {
        try (WorkerDatabases running = workerDatabases(1)) {
            running.prepare();

            IllegalStateException failure = assertThrows(IllegalStateException.class, () -> {
                try (WorkerDatabases other = workerDatabases(1)) {
                    other.drop();
                }
            });

            assertTrue(failure.getMessage().contains(logical + "_w1"), failure.getMessage());
            assertEquals("2", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w1`.customers"));
        }
    }

    @Test
    void theProcessThatCreatedTheDatabasesCanDropThemAndThenReleasesTheNumber() throws SQLException {
        try (WorkerDatabases first = workerDatabases(1)) {
            first.prepare();
            first.drop();

            assertEquals(List.of(logical + "_tpl"), mysql.databases());
            assertDoesNotThrow(() -> {
                try (WorkerDatabases other = workerDatabases(1)) {
                    other.prepare();
                }
            });
        }
    }

    @Test
    void longWorkerAndDatabaseNamesStillGetALock() throws SQLException, IOException {
        String longName = "n".repeat(52);
        database = new LogicalDatabase(longName, List.of(WorkerDatabaseFixtures.ordersDirectory(directory, "long")));
        DatabaseNames names = new DatabaseNames(List.of(longName), Integer.MAX_VALUE);

        try (WorkerDatabases workerDatabases = new WorkerDatabases(new MysqlWorkerDatabases(LiveMysql.target()), names, List.of(database))) {
            assertDoesNotThrow(workerDatabases::prepare);
            assertEquals("2", mysql.value("SELECT COUNT(*) FROM `" + longName + "_w2147483647`.customers"));
        } finally {
            mysql.execute("DROP DATABASE IF EXISTS `" + longName + "_w2147483647`");
            mysql.execute("DROP DATABASE IF EXISTS `" + longName + "_tpl`");
            mysql.execute("DELETE FROM ato_meta.templates WHERE template_name = '" + longName + "_tpl'");
        }
    }

    private WorkerDatabases workerDatabases(int worker) {
        DatabaseNames names = new DatabaseNames(List.of(logical), worker);
        return new WorkerDatabases(new MysqlWorkerDatabases(LiveMysql.target()), names, List.of(database));
    }
}
