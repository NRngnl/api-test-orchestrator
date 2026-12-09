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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = LiveMysql.URL_VARIABLE, matches = ".+")
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class WorkerCloneLiveTest {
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
    void cloneKeepsRowCountsAndRowContent() throws SQLException {
        provision(1);

        for (String table : List.of("customers", "items", "zero_ids", "audit", "gaps")) {
            assertEquals(count(logical + "_tpl", table), count(logical + "_w1", table), table);
        }
        assertEquals(mysql.rows("SELECT id, name FROM `" + logical + "_tpl`.customers ORDER BY id"),
                mysql.rows("SELECT id, name FROM `" + logical + "_w1`.customers ORDER BY id"));
        assertEquals("日本語 😀", mysql.value("SELECT name FROM `" + logical + "_w1`.customers WHERE id = 2"));
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w1`.zero_ids WHERE id = 0 AND note = 'zero'"));
    }

    @Test
    void cloneKeepsIndexesAndForeignKeys() throws SQLException {
        provision(1);

        String indexes = "SELECT TABLE_NAME, INDEX_NAME, COLUMN_NAME, NON_UNIQUE FROM information_schema.STATISTICS"
                + " WHERE TABLE_SCHEMA = '%s' ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX";
        assertFalse(mysql.rows(indexes.formatted(logical + "_w1")).isEmpty());
        assertEquals(mysql.rows(indexes.formatted(logical + "_tpl")), mysql.rows(indexes.formatted(logical + "_w1")));
        String foreignKeys = "SELECT CONSTRAINT_NAME, TABLE_NAME, REFERENCED_TABLE_NAME, REFERENCED_TABLE_SCHEMA"
                + " FROM information_schema.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA = '%s' AND REFERENCED_TABLE_NAME IS NOT NULL";
        assertEquals(List.of(List.of("fk_items_customer", "items", "customers", logical + "_w1")),
                mysql.rows(foreignKeys.formatted(logical + "_w1")));
        assertThrows(SQLException.class,
                () -> mysql.execute("INSERT INTO `" + logical + "_w1`.items (customer_id, label) VALUES (999, 'orphan')"));
    }

    @Test
    void cloneContinuesAutoIncrementWhereTheTemplateWas() throws SQLException {
        provision(1);

        mysql.execute("INSERT INTO `" + logical + "_w1`.customers (name) VALUES ('Next Customer')");
        mysql.execute("INSERT INTO `" + logical + "_w1`.zero_ids (note) VALUES ('after')");

        assertEquals("3", mysql.value("SELECT id FROM `" + logical + "_w1`.customers WHERE name = 'Next Customer'"));
        assertEquals("6", mysql.value("SELECT id FROM `" + logical + "_w1`.zero_ids WHERE note = 'after'"));
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w1`.zero_ids WHERE id = 0"));
    }

    @Test
    void cloneContinuesAutoIncrementPastRowsDeletedFromTheTemplate() throws SQLException {
        provision(1);

        mysql.execute("INSERT INTO `" + logical + "_tpl`.gaps (note) VALUES ('next')");
        mysql.execute("INSERT INTO `" + logical + "_w1`.gaps (note) VALUES ('next')");

        assertEquals("4", mysql.value("SELECT id FROM `" + logical + "_tpl`.gaps WHERE note = 'next'"));
        assertEquals("4", mysql.value("SELECT id FROM `" + logical + "_w1`.gaps WHERE note = 'next'"));
    }

    @Test
    void cloneKeepsTheSqlModeTheTriggerWasCreatedUnder() throws SQLException {
        provision(1);

        String modes = "SELECT TRIGGER_NAME, SQL_MODE FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = '%s'";
        assertEquals(List.of(List.of("items_audit", "STRICT_TRANS_TABLES,NO_ENGINE_SUBSTITUTION")),
                mysql.rows(modes.formatted(logical + "_tpl")));
        assertEquals(mysql.rows(modes.formatted(logical + "_tpl")), mysql.rows(modes.formatted(logical + "_w1")));
    }

    @Test
    void cloneKeepsGeneratedColumnsDefaultsViewsAndTriggers() throws SQLException {
        provision(1);
        String worker = "`" + logical + "_w1`";

        assertEquals("6", mysql.value("SELECT double_qty FROM " + worker + ".items WHERE label = 'widget'"));
        assertEquals("3", mysql.value("SELECT COUNT(*) FROM " + worker + ".item_labels_sorted"));
        mysql.execute("INSERT INTO " + worker + ".items (customer_id, label) VALUES (1, 'extra')");
        assertEquals("4", mysql.value("SELECT COUNT(*) FROM " + worker + ".item_labels"));
        assertEquals("item extra", mysql.value("SELECT note FROM " + worker + ".audit"));
        assertEquals("3", mysql.value("SELECT COUNT(*) FROM `" + logical + "_tpl`.item_labels"));
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM `" + logical + "_tpl`.audit"));
    }

    @Test
    void viewsInTheCloneReadTheCloneRows() throws SQLException {
        provision(1);
        provision(2);

        mysql.execute("DELETE FROM `" + logical + "_w1`.items");

        assertEquals("0", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w1`.item_labels"));
        assertEquals("3", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w2`.item_labels"));
        assertEquals("3", mysql.value("SELECT COUNT(*) FROM `" + logical + "_tpl`.item_labels"));
    }

    @Test
    void provisioningAgainReplacesTheWorkerDatabaseWithAFreshClone() throws SQLException {
        provision(1);
        mysql.execute("DELETE FROM `" + logical + "_w1`.items");
        mysql.execute("DELETE FROM `" + logical + "_w1`.customers WHERE id = 1");

        provision(1);

        assertEquals("2", count(logical + "_w1", "customers"));
        assertEquals("3", count(logical + "_w1", "items"));
    }

    @Test
    void cloneCopiesDatabaseCharacterSet() throws SQLException, IOException {
        database = new LogicalDatabase(logical, List.of(WorkerDatabaseFixtures.directory(directory, "latin",
                "01.sql", "ALTER DATABASE CHARACTER SET latin1 COLLATE latin1_general_ci;\n"
                        + "CREATE TABLE words (w VARCHAR(10)) ENGINE=InnoDB;")));

        provision(1);

        String charset = "SELECT DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA"
                + " WHERE SCHEMA_NAME = '%s'";
        assertEquals(List.of(List.of("latin1", "latin1_general_ci")), mysql.rows(charset.formatted(logical + "_w1")));
    }

    @Test
    void workerNumbersThatShareAPrefixStayDistinct() throws SQLException {
        provision(1);
        provision(10);

        assertEquals(List.of(logical + "_tpl", logical + "_w1", logical + "_w10"), mysql.databases());
    }

    @Test
    void storedRoutinesAreRefusedInsteadOfBeingLeftOutOfTheClone() throws SQLException, IOException {
        database = new LogicalDatabase(logical, List.of(WorkerDatabaseFixtures.directory(directory, "routine",
                "01.sql", "CREATE PROCEDURE noop() BEGIN END;")));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> provision(1));

        assertTrue(failure.getMessage().contains("Stored routines and events cannot be cloned"), failure.getMessage());
    }

    private void provision(int worker) {
        DatabaseNames names = new DatabaseNames(List.of(logical), worker);
        try (WorkerDatabases workerDatabases = new WorkerDatabases(
                new MysqlWorkerDatabases(LiveMysql.target()), names, List.of(database))) {
            workerDatabases.prepare();
        }
    }

    private String count(String schema, String table) throws SQLException {
        return mysql.value("SELECT COUNT(*) FROM `" + schema + "`." + (table.contains(".") ? table : "`" + table + "`"));
    }
}
