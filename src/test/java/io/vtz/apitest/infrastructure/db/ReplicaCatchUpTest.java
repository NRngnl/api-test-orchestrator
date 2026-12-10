package io.vtz.apitest.infrastructure.db;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplicaCatchUpTest {
    private static final String REPLICA = "jdbc:mysql://replica.example:3306/";
    private static final ReplicaCatchUp.Position POSITION = new ReplicaCatchUp.Position("mysql-bin.000003", "157");

    @Test
    void thePrimaryPositionIsTheFileAndOffsetOfTheFirstStatusRow() {
        List<List<String>> status = List.of(List.of("mysql-bin.000003", "157", "", "", ""));

        assertEquals(POSITION, ReplicaCatchUp.positionOf(status, REPLICA));
    }

    @Test
    void aPrimaryWithoutBinaryLoggingFailsAndNamesTheReplicaAndTheSetting() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ReplicaCatchUp.positionOf(List.of(), REPLICA));

        assertTrue(failure.getMessage().contains("Binary logging is off on the primary"), failure.getMessage());
        assertTrue(failure.getMessage().contains(REPLICA), failure.getMessage());
        assertTrue(failure.getMessage().contains("mysql.replicaJdbcUrl"), failure.getMessage());
    }

    @Test
    void aNullWaitResultMeansReplicationIsNotRunningAndNamesTheReplica() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ReplicaCatchUp.requireApplied(null, REPLICA, POSITION, 60));

        assertTrue(failure.getMessage().startsWith("Replication is not running on " + REPLICA), failure.getMessage());
    }

    @Test
    void aWaitResultOfMinusOneIsATimeoutThatNamesTheReplicaThePositionAndTheLimit() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ReplicaCatchUp.requireApplied("-1", REPLICA, POSITION, 60));

        assertTrue(failure.getMessage().contains("Timed out after 60 s"), failure.getMessage());
        assertTrue(failure.getMessage().contains(REPLICA), failure.getMessage());
        assertTrue(failure.getMessage().contains("mysql-bin.000003:157"), failure.getMessage());
    }

    @Test
    void anEventCountMeansTheReplicaHasAppliedThePosition() {
        assertDoesNotThrow(() -> ReplicaCatchUp.requireApplied("0", REPLICA, POSITION, 60));
        assertDoesNotThrow(() -> ReplicaCatchUp.requireApplied("12", REPLICA, POSITION, 60));
    }

    @Test
    void onlyAParseErrorMeansTheServerLacksShowBinaryLogStatus() {
        assertTrue(ReplicaCatchUp.lacksBinaryLogStatus(1064));
        assertFalse(ReplicaCatchUp.lacksBinaryLogStatus(1227));
        assertFalse(ReplicaCatchUp.lacksBinaryLogStatus(1045));
        assertFalse(ReplicaCatchUp.lacksBinaryLogStatus(1046));
        assertFalse(ReplicaCatchUp.lacksBinaryLogStatus(1305));
        assertFalse(ReplicaCatchUp.lacksBinaryLogStatus(0));
    }

    @Test
    void onlyAnUnknownFunctionErrorMeansTheServerLacksSourcePosWait() {
        assertTrue(ReplicaCatchUp.lacksSourcePosWait(1305));
        assertTrue(ReplicaCatchUp.lacksSourcePosWait(1046));
        assertFalse(ReplicaCatchUp.lacksSourcePosWait(1227));
        assertFalse(ReplicaCatchUp.lacksSourcePosWait(1045));
        assertFalse(ReplicaCatchUp.lacksSourcePosWait(1064));
        assertFalse(ReplicaCatchUp.lacksSourcePosWait(0));
    }

    @Test
    void urlsLoseTheirPasswordsAndUserInfoButKeepHostAndOtherParameters() {
        assertEquals(REPLICA, ReplicaCatchUp.withoutCredentials(REPLICA));
        assertEquals("jdbc:mysql://replica:3306/?useSSL=false&password=***&x=1",
                ReplicaCatchUp.withoutCredentials("jdbc:mysql://replica:3306/?useSSL=false&password=fake-pass&x=1"));
        assertEquals("jdbc:mysql://replica:3306/?PASSWORD1=***",
                ReplicaCatchUp.withoutCredentials("jdbc:mysql://replica:3306/?PASSWORD1=fake-pass"));
        String withUserInfo = ReplicaCatchUp.withoutCredentials("jdbc:mysql://root:fake-pass@replica:3306/db");
        assertEquals("jdbc:mysql://replica:3306/db", withUserInfo);
        assertFalse(withUserInfo.contains("fake-pass"));
    }

    @Test
    void everyHostOfAMultiHostUrlLosesItsUserInfo() {
        assertEquals("jdbc:mysql://replica-a:3306,replica-b:3306/db",
                ReplicaCatchUp.withoutCredentials("jdbc:mysql://root:fake-a@replica-a:3306,app:fake-b@replica-b:3306/db"));
    }

    @Test
    void driverProseWithAnAtSignIsLeftReadable() {
        String message = "Access denied for user 'app'@'192.0.2.1' (using password: YES)";
        assertEquals(message, ReplicaCatchUp.withoutCredentials(message));
    }
}
