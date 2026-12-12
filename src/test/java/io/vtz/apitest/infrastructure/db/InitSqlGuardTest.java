package io.vtz.apitest.infrastructure.db;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InitSqlGuardTest {
    @Test
    void acceptsOrdinarySchemaAndSeedStatements() {
        String sql = """
                CREATE TABLE t (id INT PRIMARY KEY, `database` VARCHAR(10) DEFAULT 'USE x');
                INSERT INTO t VALUES (1, 'CREATE DATABASE x');
                -- USE other;
                /* CREATE DATABASE other; */
                CREATE VIEW v AS SELECT * FROM t USE INDEX (PRIMARY);
                CREATE TRIGGER g BEFORE INSERT ON t FOR EACH ROW SET NEW.id = NEW.id;
                """;

        assertNull(InitSqlGuard.forbiddenStatement(sql));
    }

    @Test
    void refusesUseInAnyCaseAfterWhitespaceCommentsOrAnEarlierStatement() {
        assertEquals("USE", InitSqlGuard.forbiddenStatement("use other;"));
        assertEquals("USE", InitSqlGuard.forbiddenStatement("SELECT 1;\n  /* c */ USE other;"));
        assertEquals("USE", InitSqlGuard.forbiddenStatement("USE `other`"));
    }

    @Test
    void refusesStatementsThatCreateOrDropADatabase() {
        assertEquals("CREATE DATABASE", InitSqlGuard.forbiddenStatement("CREATE DATABASE IF NOT EXISTS other;"));
        assertEquals("CREATE SCHEMA", InitSqlGuard.forbiddenStatement("create schema other"));
        assertEquals("DROP DATABASE", InitSqlGuard.forbiddenStatement("SELECT 1; DROP /* x */ DATABASE other;"));
    }

    @Test
    void acceptsAlterDatabaseWithoutANameBecauseItChangesTheCurrentDatabase() {
        assertNull(InitSqlGuard.forbiddenStatement("ALTER DATABASE CHARACTER SET latin1 COLLATE latin1_general_ci;"));
    }

    @Test
    void refusesDelimiter() {
        assertEquals("DELIMITER", InitSqlGuard.forbiddenStatement("DELIMITER ;;\nSELECT 1;;"));
    }

    @Test
    void doesNotMistakeTablesOrIndexesNamedLikeKeywordsForThem() {
        assertNull(InitSqlGuard.forbiddenStatement("CREATE TABLE `use` (id INT); CREATE TABLE schema_info (id INT);"));
    }

    @Test
    void detectsStatementsAndVersionCommentsThatMayMutateSessionState() {
        assertTrue(InitSqlGuard.inspect("SET SESSION sql_mode = 'ANSI_QUOTES'; CREATE TABLE t (id INT);").mayMutateSession());
        assertTrue(InitSqlGuard.inspect("CREATE TABLE a (id INT); /*!50000 SET @x = 1 */;").mayMutateSession());
        assertTrue(InitSqlGuard.inspect("CREATE TEMPORARY TABLE tmp (id INT);").mayMutateSession());
        assertFalse(InitSqlGuard.inspect(
                "CREATE TABLE t (id INT); INSERT INTO t VALUES (1); CREATE TRIGGER g BEFORE INSERT ON t FOR EACH ROW SET NEW.id = NEW.id;")
                .mayMutateSession());
    }
}
