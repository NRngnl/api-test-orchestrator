package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.service.WorkerDatabases;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = LiveMysql.URL_VARIABLE, matches = ".+")
@EnabledIfEnvironmentVariable(named = LiveMysql.REPLICA_URL_VARIABLE, matches = ".+")
@Timeout(value = 300, unit = TimeUnit.SECONDS)
class ReplicaWaitLiveTest {
    private static final int SHORT_TIMEOUT_SECONDS = 2;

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
    void restoreReplicationAndDropEverything() throws SQLException {
        try {
            mysql.replicaExecute("STOP REPLICA");
            mysql.replicaExecute("CHANGE REPLICATION SOURCE TO SOURCE_DELAY = 0");
            mysql.replicaExecute("START REPLICA");
        } finally {
            mysql.close();
        }
    }

    @Test
    void prepareReturnsOnlyOnceTheReplicaHasTheWorkerDatabaseEvenWhenItAppliesLate() throws SQLException {
        delayReplicaBySeconds(3);

        provision(1, null);
        assertEquals("0", replicaTriggers(1), "without the wait the replica is still behind");

        provision(2, LiveMysql.replicaTarget());

        assertEquals("1", replicaTriggers(2));
        assertEquals("2", mysql.replicaValue("SELECT COUNT(*) FROM `" + logical + "_w2`.customers"));
        assertEquals("3", mysql.replicaValue("SELECT COUNT(*) FROM `" + logical + "_w2`.items"));
    }

    @Test
    void prepareReturnsPromptlyWhenTheReplicaIsCurrent() throws SQLException {
        provision(1, LiveMysql.replicaTarget());

        assertEquals("1", replicaTriggers(1));
    }

    @Test
    void aStoppedSqlThreadFailsFastNamingTheReplica() throws SQLException {
        mysql.replicaExecute("STOP REPLICA SQL_THREAD");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> provision(1, LiveMysql.replicaTarget()));

        assertTrue(failure.getMessage().startsWith("Replication is not running on " + LiveMysql.replicaTarget().jdbcUrl()),
                failure.getMessage());
    }

    @Test
    void aServerThatIsNotAReplicaFailsAsNotRunning() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> provision(1, LiveMysql.target()));

        assertTrue(failure.getMessage().startsWith("Replication is not running on " + LiveMysql.target().jdbcUrl()),
                failure.getMessage());
    }

    @Test
    void aReplicaThatStaysBehindPastTheTimeoutFailsWithTheLimitAndTheReplicaUrl() throws SQLException {
        delayReplicaBySeconds(60);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> provision(1, LiveMysql.replicaTarget(), SHORT_TIMEOUT_SECONDS));

        assertTrue(failure.getMessage().contains("Timed out after " + SHORT_TIMEOUT_SECONDS + " s"), failure.getMessage());
        assertTrue(failure.getMessage().contains(LiveMysql.replicaTarget().jdbcUrl()), failure.getMessage());
    }

    @Test
    void aReplicaThatCannotBeReachedFailsNamingItsUrl() {
        DatabaseTarget unreachable = new DatabaseTarget("jdbc:mysql://127.0.0.1:1/", "root", "");

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> provision(1, unreachable));

        assertTrue(failure.getMessage().contains("jdbc:mysql://127.0.0.1:1/"), failure.getMessage());
    }

    private void delayReplicaBySeconds(int seconds) throws SQLException {
        mysql.replicaExecute("STOP REPLICA");
        mysql.replicaExecute("CHANGE REPLICATION SOURCE TO SOURCE_DELAY = " + seconds);
        mysql.replicaExecute("START REPLICA");
    }

    private String replicaTriggers(int worker) throws SQLException {
        return mysql.replicaValue("SELECT COUNT(*) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = '"
                + logical + "_w" + worker + "'");
    }

    private void provision(int worker, DatabaseTarget replica) {
        provision(worker, replica, 60);
    }

    private void provision(int worker, DatabaseTarget replica, int timeoutSeconds) {
        DatabaseNames names = new DatabaseNames(List.of(logical), worker);
        try (WorkerDatabases workerDatabases = new WorkerDatabases(
                new MysqlWorkerDatabases(LiveMysql.target(), replica, timeoutSeconds), names, List.of(database))) {
            workerDatabases.prepare();
        }
    }
}
