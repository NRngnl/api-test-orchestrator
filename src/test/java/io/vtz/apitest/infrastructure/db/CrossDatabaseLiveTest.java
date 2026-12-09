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
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@EnabledIfEnvironmentVariable(named = LiveMysql.URL_VARIABLE, matches = ".+")
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class CrossDatabaseLiveTest {
    @TempDir
    Path directory;

    private final LiveMysql mysql = new LiveMysql();
    private String orders;
    private String billing;
    private List<LogicalDatabase> databases;
    private Path ordersSources;

    @BeforeEach
    void prepareSources() throws IOException {
        orders = mysql.name("orders");
        billing = mysql.name("billing");
        ordersSources = WorkerDatabaseFixtures.directory(directory, "orders",
                "01.sql", """
                        CREATE TABLE items (id INT AUTO_INCREMENT PRIMARY KEY, label VARCHAR(50)) ENGINE=InnoDB;
                        CREATE TABLE audit (id INT AUTO_INCREMENT PRIMARY KEY, note VARCHAR(100)) ENGINE=InnoDB;
                        CREATE TRIGGER items_audit AFTER INSERT ON items FOR EACH ROW
                          INSERT INTO %s.audit (note) VALUES (CONCAT('ins ', NEW.id));
                        INSERT INTO items (label) VALUES ('seed');
                        """.formatted(orders));
        Path billingSources = WorkerDatabaseFixtures.directory(directory, "billing",
                "01.sql", """
                        CREATE TABLE invoice_lines (
                          id INT AUTO_INCREMENT PRIMARY KEY,
                          item_id INT NOT NULL,
                          CONSTRAINT fk_line_item FOREIGN KEY (item_id) REFERENCES %1$s.items (id) ON DELETE CASCADE
                        ) ENGINE=InnoDB;
                        INSERT INTO invoice_lines (item_id) VALUES (1);
                        CREATE VIEW item_names AS
                          SELECT l.id AS line_id, i.label FROM invoice_lines l JOIN %1$s.items i ON i.id = l.item_id;
                        """.formatted(orders));
        databases = List.of(new LogicalDatabase(orders, List.of(ordersSources)),
                new LogicalDatabase(billing, List.of(billingSources)));
    }

    @AfterEach
    void dropEverything() throws SQLException {
        mysql.close();
    }

    @Test
    void theLogicalDatabasesAreNeitherCreatedNorWrittenByTheTemplateLoad() throws SQLException {
        mysql.execute("CREATE DATABASE `" + orders + "`");
        mysql.execute("CREATE TABLE `" + orders + "`.items (id INT AUTO_INCREMENT PRIMARY KEY, label VARCHAR(50))");
        mysql.execute("CREATE TABLE `" + orders + "`.audit (id INT AUTO_INCREMENT PRIMARY KEY, note VARCHAR(100))");

        provision(1);

        assertEquals("0", mysql.value("SELECT COUNT(*) FROM `" + orders + "`.audit"));
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM `" + orders + "`.items"));
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + orders + "_tpl`.audit"));
    }

    @Test
    void withoutLogicalDatabasesTheTemplatesAndWorkersAreComplete() throws SQLException {
        provision(1);
        provision(2);

        assertEquals(List.of(billing + "_tpl", billing + "_w1", billing + "_w2",
                orders + "_tpl", orders + "_w1", orders + "_w2"), mysql.databases());
    }

    @Test
    void foreignKeysViewsAndTriggersPointAtTheSameWorkersDatabases() throws SQLException {
        provision(1);
        provision(2);

        String references = "SELECT REFERENCED_TABLE_SCHEMA FROM information_schema.KEY_COLUMN_USAGE"
                + " WHERE TABLE_SCHEMA = '%s' AND REFERENCED_TABLE_NAME IS NOT NULL";
        assertEquals(List.of(List.of(orders + "_w1")), mysql.rows(references.formatted(billing + "_w1")));
        assertEquals(List.of(List.of(orders + "_w2")), mysql.rows(references.formatted(billing + "_w2")));

        mysql.execute("UPDATE `" + orders + "_w1`.items SET label = 'worker one'");
        assertEquals("worker one", mysql.value("SELECT label FROM `" + billing + "_w1`.item_names"));
        assertEquals("seed", mysql.value("SELECT label FROM `" + billing + "_w2`.item_names"));

        mysql.execute("INSERT INTO `" + orders + "_w1`.items (label) VALUES ('added in one')");
        assertEquals(List.of("ins 1", "ins 2"), mysql.rows("SELECT note FROM `" + orders + "_w1`.audit ORDER BY id")
                .stream().map(List::getFirst).toList());
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + orders + "_w2`.audit"));
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + orders + "_tpl`.audit"));
    }

    @Test
    void aWorkersForeignKeyAcceptsItsOwnRowsAndCascadesOnlyInsideTheWorker() throws SQLException {
        provision(1);
        provision(2);

        mysql.execute("INSERT INTO `" + orders + "_w1`.items (id, label) VALUES (11, 'only in one')");
        mysql.execute("INSERT INTO `" + billing + "_w1`.invoice_lines (item_id) VALUES (11)");
        assertThrows(SQLException.class,
                () -> mysql.execute("INSERT INTO `" + billing + "_w2`.invoice_lines (item_id) VALUES (11)"));

        mysql.execute("DELETE FROM `" + orders + "_w1`.items");

        assertEquals("0", mysql.value("SELECT COUNT(*) FROM `" + billing + "_w1`.invoice_lines"));
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + billing + "_w2`.invoice_lines"));
    }

    @Test
    void provisioningAgainAndReloadingTheReferencedTemplateWorkDespiteForeignKeysBetweenDatabases()
            throws SQLException, IOException {
        provision(1);
        provision(1);
        Files.writeString(ordersSources.resolve("01.sql"), Files.readString(ordersSources.resolve("01.sql"))
                + "INSERT INTO items (label) VALUES ('second seed');\n");

        provision(2);

        assertEquals("2", mysql.value("SELECT COUNT(*) FROM `" + orders + "_w2`.items"));
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + billing + "_w2`.item_names"));
    }

    @Test
    void dropRemovesAWorkersDatabasesThatReferenceEachOther() throws SQLException {
        provision(1);
        provision(2);

        try (WorkerDatabases workerDatabases = workerDatabases(1)) {
            workerDatabases.drop();
        }

        assertEquals(List.of(billing + "_tpl", billing + "_w2", orders + "_tpl", orders + "_w2"), mysql.databases());
    }

    private void provision(int worker) {
        try (WorkerDatabases workerDatabases = workerDatabases(worker)) {
            workerDatabases.prepare();
        }
    }

    private WorkerDatabases workerDatabases(int worker) {
        DatabaseNames names = new DatabaseNames(List.of(orders, billing), worker);
        return new WorkerDatabases(new MysqlWorkerDatabases(LiveMysql.target()), names, databases);
    }
}
