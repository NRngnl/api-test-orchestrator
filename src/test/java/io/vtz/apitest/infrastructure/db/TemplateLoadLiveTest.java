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
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = LiveMysql.URL_VARIABLE, matches = ".+")
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class TemplateLoadLiveTest {
    @TempDir
    Path directory;

    private final LiveMysql mysql = new LiveMysql();
    private String logical;
    private Path sources;
    private LogicalDatabase database;

    @BeforeEach
    void createSources() throws IOException {
        logical = mysql.name("orders");
        sources = WorkerDatabaseFixtures.ordersDirectory(directory, "orders");
        database = new LogicalDatabase(logical, List.of(sources));
    }

    @AfterEach
    void dropEverything() throws SQLException {
        mysql.close();
    }

    @Test
    void templateIsLoadedFromTheSourcesAndItsHashIsRecordedOutsideIt() throws SQLException {
        provision(1);

        assertEquals("2", mysql.value("SELECT COUNT(*) FROM `" + logical + "_tpl`.customers"));
        assertEquals(SqlSources.resolve(database.initSql()).hash(List.of(logical)),
                mysql.value("SELECT source_hash FROM ato_meta.templates WHERE template_name = '" + logical + "_tpl'"));
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_NAME = 'templates'"
                + " AND TABLE_SCHEMA IN ('" + logical + "_tpl', '" + logical + "_w1')"));
    }

    @Test
    void templateIsReusedWhenTheSourcesAreUnchanged() throws SQLException {
        provision(1);
        mysql.execute("INSERT INTO `" + logical + "_tpl`.audit (note) VALUES ('left in the template')");

        provision(2);

        assertEquals("left in the template", mysql.value("SELECT note FROM `" + logical + "_w2`.audit"));
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + logical + "_tpl`.audit"));
    }

    @Test
    void templateIsReloadedWhenASourceChangesAndEarlierWorkersKeepTheirData() throws SQLException, IOException {
        provision(1);
        Files.writeString(sources.resolve("02_seed.sql"),
                WorkerDatabaseFixtures.SEED + "INSERT INTO customers (name) VALUES ('Third Customer');\n");

        provision(2);

        assertEquals("3", mysql.value("SELECT COUNT(*) FROM `" + logical + "_tpl`.customers"));
        assertEquals("3", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w2`.customers"));
        assertEquals("2", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w1`.customers"));
    }

    @Test
    void sameContentAtAnotherPathIsStillCurrent() throws SQLException, IOException {
        provision(1);
        mysql.execute("INSERT INTO `" + logical + "_tpl`.audit (note) VALUES ('kept')");
        Path copy = WorkerDatabaseFixtures.ordersDirectory(directory, "elsewhere");
        database = new LogicalDatabase(logical, List.of(copy));

        provision(2);

        assertEquals("kept", mysql.value("SELECT note FROM `" + logical + "_w2`.audit"));
    }

    @Test
    void failureInALaterStatementOfAFileFailsTheLoadAndTheNextRunRecovers() throws SQLException, IOException {
        Path broken = WorkerDatabaseFixtures.directory(directory, "broken",
                "01.sql", "CREATE TABLE notes (id INT AUTO_INCREMENT PRIMARY KEY, note VARCHAR(10));\n"
                        + "INSERT INTO notes (note) VALUES ('first');\nINSERT INTO missing_table VALUES (1);\n");
        database = new LogicalDatabase(logical, List.of(broken));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> provision(1));

        assertTrue(failure.getMessage().contains("01.sql"), failure.getMessage());
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM ato_meta.templates WHERE template_name = '" + logical + "_tpl'"));

        Files.writeString(broken.resolve("01.sql"),
                "CREATE TABLE notes (id INT AUTO_INCREMENT PRIMARY KEY, note VARCHAR(10));\nINSERT INTO notes (note) VALUES ('first');\n");
        provision(1);

        assertEquals("1", mysql.value("SELECT COUNT(*) FROM `" + logical + "_w1`.notes"));
    }

    @Test
    void sourcesLoadInListedOrderAndDirectoryFilesInNameOrder() throws SQLException, IOException {
        Path schema = Files.writeString(directory.resolve("notes.sql"),
                "CREATE TABLE notes (id INT AUTO_INCREMENT PRIMARY KEY, note VARCHAR(10));\n");
        Path seeds = WorkerDatabaseFixtures.directory(directory, "seeds",
                "b_second.sql", "INSERT INTO notes (note) VALUES ('second');\n",
                "a_first.sql", "INSERT INTO notes (note) VALUES ('first');\n",
                "ignored.txt", "INSERT INTO notes (note) VALUES ('ignored');\n");
        Path last = Files.writeString(directory.resolve("last.txt"), "INSERT INTO notes (note) VALUES ('last');\n");
        database = new LogicalDatabase(logical, List.of(schema, seeds, last));

        provision(1);

        assertEquals(List.of(List.of("1", "first"), List.of("2", "second"), List.of("3", "last")),
                mysql.rows("SELECT id, note FROM `" + logical + "_w1`.notes ORDER BY id"));
    }

    @Test
    void sessionSettingsOfOneSourceFileDoNotLeakIntoTheNext() throws SQLException, IOException {
        Path sources = WorkerDatabaseFixtures.directory(directory, "sessions",
                "01.sql", "SET SESSION sql_mode = 'ANSI_QUOTES';\nCREATE TABLE notes (id INT PRIMARY KEY);\n",
                "02.sql", "CREATE TRIGGER notes_guard BEFORE INSERT ON notes FOR EACH ROW SET NEW.id = NEW.id;\n");
        database = new LogicalDatabase(logical, List.of(sources));

        provision(1);

        String defaultMode = mysql.value("SELECT @@GLOBAL.sql_mode");
        assertEquals(defaultMode, mysql.value("SELECT SQL_MODE FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = '"
                + logical + "_tpl'"));
    }

    @Test
    void missingSourcePathFailsNamingIt() {
        Path missing = directory.resolve("absent");
        database = new LogicalDatabase(logical, List.of(missing));

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> provision(1));

        assertTrue(failure.getMessage().contains(missing.toString()), failure.getMessage());
    }

    @Test
    void theLogicalDatabaseItselfIsNeverCreatedOrChanged() throws SQLException {
        mysql.execute("CREATE DATABASE `" + logical + "`");
        mysql.execute("CREATE TABLE `" + logical + "`.keep (id INT PRIMARY KEY)");
        mysql.execute("INSERT INTO `" + logical + "`.keep VALUES (7)");

        provision(1);

        assertEquals("7", mysql.value("SELECT id FROM `" + logical + "`.keep"));
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '"
                + logical + "' AND TABLE_NAME = 'customers'"));
    }

    @Test
    void aFileThatCreatesAndUsesAnotherDatabaseIsRefusedBeforeAnythingIsCreated() throws SQLException, IOException {
        String stray = mysql.name("stray");
        Path dump = WorkerDatabaseFixtures.directory(directory, "dump",
                "01.sql", "CREATE DATABASE IF NOT EXISTS `" + stray + "`;\nUSE `" + stray + "`;\nCREATE TABLE t (id INT);\n");
        database = new LogicalDatabase(logical, List.of(dump));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> provision(1));

        assertTrue(failure.getMessage().contains("01.sql"), failure.getMessage());
        assertTrue(failure.getMessage().contains("CREATE DATABASE"), failure.getMessage());
        assertEquals(List.of(), mysql.databases());
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM ato_meta.templates WHERE template_name = '" + logical + "_tpl'"));
    }

    @Test
    void aFileThatSwitchesDatabasesThroughAVersionCommentFailsAndIsNotRecorded() throws SQLException, IOException {
        String other = mysql.name("other");
        mysql.execute("CREATE DATABASE `" + other + "`");
        Path sneaky = WorkerDatabaseFixtures.directory(directory, "sneaky",
                "01.sql", "CREATE TABLE a (id INT);\n/*!50000 USE `" + other + "` */;\nCREATE TABLE b (id INT);\n");
        database = new LogicalDatabase(logical, List.of(sneaky));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> provision(1));

        assertTrue(failure.getMessage().contains("01.sql"), failure.getMessage());
        assertTrue(failure.getMessage().contains("changed the current database to " + other), failure.getMessage());
        assertEquals("1", mysql.value("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '" + other + "'"));
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM ato_meta.templates WHERE template_name = '" + logical + "_tpl'"));
    }

    @Test
    void aTemplateWithATableNamedLikeALogicalDatabaseIsRefusedAndNotRecorded() throws SQLException, IOException {
        Path ambiguous = WorkerDatabaseFixtures.directory(directory, "ambiguous",
                "01.sql", "CREATE TABLE `" + logical + "` (id INT PRIMARY KEY);\n");
        database = new LogicalDatabase(logical, List.of(ambiguous));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> provision(1));

        assertTrue(failure.getMessage().contains("named like logical databases"), failure.getMessage());
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM ato_meta.templates WHERE template_name = '" + logical + "_tpl'"));
    }

    @Test
    void aReferenceToALogicalDatabaseThatCouldNotBeRewrittenIsRefusedAndNotRecorded() throws SQLException, IOException {
        mysql.execute("CREATE DATABASE `" + logical + "`");
        mysql.execute("CREATE TABLE `" + logical + "`.parents (id INT PRIMARY KEY) ENGINE=InnoDB");
        String referencing = mysql.name("referencing");
        Path spaced = WorkerDatabaseFixtures.directory(directory, "spaced",
                "01.sql", "CREATE TABLE children (id INT PRIMARY KEY, parent_id INT,"
                        + " FOREIGN KEY (parent_id) REFERENCES " + logical + " . parents (id)) ENGINE=InnoDB;\n");
        LogicalDatabase other = new LogicalDatabase(referencing, List.of(spaced));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> {
            DatabaseNames names = new DatabaseNames(List.of(logical, referencing), 1);
            try (WorkerDatabases workerDatabases = new WorkerDatabases(
                    new MysqlWorkerDatabases(LiveMysql.target()), names, List.of(other))) {
                workerDatabases.prepare();
            }
        });

        assertTrue(failure.getMessage().contains("no spaces around the dot"), failure.getMessage());
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM ato_meta.templates WHERE template_name = '" + referencing + "_tpl'"));
    }

    @Test
    void aTriggerThatNamesALogicalDatabaseWithSpacesAroundTheDotIsRefusedAndNotRecorded() throws SQLException, IOException {
        Path spaced = WorkerDatabaseFixtures.directory(directory, "spaced-trigger",
                "01.sql", "CREATE TABLE items (id INT PRIMARY KEY);\nCREATE TABLE audit (id INT PRIMARY KEY);\n"
                        + "CREATE TRIGGER items_audit AFTER INSERT ON items FOR EACH ROW\n"
                        + "  INSERT INTO `" + logical + "` . audit (id) VALUES (NEW.id);\n");
        database = new LogicalDatabase(logical, List.of(spaced));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> provision(1));

        assertTrue(failure.getMessage().contains("trigger items_audit"), failure.getMessage());
        assertEquals("0", mysql.value("SELECT COUNT(*) FROM ato_meta.templates WHERE template_name = '" + logical + "_tpl'"));
    }

    private void provision(int worker) {
        DatabaseNames names = new DatabaseNames(List.of(logical), worker);
        try (WorkerDatabases workerDatabases = new WorkerDatabases(
                new MysqlWorkerDatabases(LiveMysql.target()), names, List.of(database))) {
            workerDatabases.prepare();
        }
    }
}
