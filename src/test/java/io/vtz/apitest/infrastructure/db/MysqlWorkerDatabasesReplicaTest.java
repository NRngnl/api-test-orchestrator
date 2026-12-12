package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.domain.db.DatabaseTarget;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MysqlWorkerDatabasesReplicaTest {
    @Test
    void connectionPropertiesEnableMultiQueriesLocalSessionStateAndDisableTimeStats() {
        Properties props = MysqlWorkerDatabases.connectionProperties(
                new DatabaseTarget("jdbc:mysql://127.0.0.1:3306/", "setup", "secret"));

        assertEquals("true", props.getProperty("allowMultiQueries"));
        assertEquals("true", props.getProperty("useLocalSessionState"));
        assertEquals("false", props.getProperty("maintainTimeStats"));
        assertEquals("setup", props.getProperty("user"));
        assertEquals("secret", props.getProperty("password"));
    }

    @Test
    void withoutAReplicaNothingIsWaitedForAndNoConnectionIsOpened() {
        assertDoesNotThrow(() -> new MysqlWorkerDatabases(null, null).awaitReplica());
    }

    @Test
    void aReplicaThatCannotBeReachedFailsNamingItsUrlWithoutThePassword() {
        DatabaseTarget primary = new DatabaseTarget("jdbc:mysql://127.0.0.1:1/", "setup", "primary-secret");
        DatabaseTarget replica = new DatabaseTarget("jdbc:mysql://127.0.0.1:1/?password=url-secret", "setup", "replica-secret");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new MysqlWorkerDatabases(primary, replica).awaitReplica());

        assertTrue(failure.getMessage().contains("jdbc:mysql://127.0.0.1:1/?password=***"), failure.getMessage());
        assertFalse(failure.getMessage().contains("url-secret"), failure.getMessage());
        assertFalse(failure.getMessage().contains("replica-secret"), failure.getMessage());
        assertFalse(failure.getMessage().contains("primary-secret"), failure.getMessage());
    }

    @Test
    void theDriversOwnErrorTextDoesNotLeakCredentialsFromTheUrl() {
        DatabaseTarget primary = new DatabaseTarget("jdbc:mysql://127.0.0.1:1/", "setup", "primary-secret");
        DatabaseTarget replica = new DatabaseTarget("jdbc:nosuchdb://user:userinfo-secret@host/?password=url-secret", "setup", "replica-secret");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new MysqlWorkerDatabases(primary, replica).awaitReplica());

        assertFalse(failure.getMessage().contains("url-secret"), failure.getMessage());
        assertFalse(failure.getMessage().contains("userinfo-secret"), failure.getMessage());
    }
}
