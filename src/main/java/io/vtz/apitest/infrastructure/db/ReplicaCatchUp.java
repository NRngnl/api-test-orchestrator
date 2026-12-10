package io.vtz.apitest.infrastructure.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.regex.Pattern;

final class ReplicaCatchUp {
    private static final int PARSE_ERROR = 1064;
    private static final int NO_DATABASE_SELECTED = 1046;
    private static final int FUNCTION_DOES_NOT_EXIST = 1305;
    private static final String TIMED_OUT = "-1";
    private static final Pattern PASSWORD_PARAMETER = Pattern.compile("(?i)(password\\d?)=[^&;]*");
    private static final Pattern USER_INFO = Pattern.compile("(//|,)[^/@?,\\s]*@");

    record Position(String file, String offset) {
    }

    private ReplicaCatchUp() {
    }

    static void await(Connection primary, Connection replica, String replicaUrl, int timeoutSeconds) throws SQLException {
        Position position = positionOf(binaryLogStatus(primary), replicaUrl);
        requireApplied(applied(replica, position, timeoutSeconds), replicaUrl, position, timeoutSeconds);
    }

    static Position positionOf(List<List<String>> status, String replicaUrl) {
        if (status.isEmpty()) {
            throw new IllegalStateException("Binary logging is off on the primary, so ato cannot tell when the replica "
                    + replicaUrl + " has the worker databases. Turn on log_bin on the primary or remove mysql.replicaJdbcUrl");
        }
        return new Position(status.getFirst().get(0), status.getFirst().get(1));
    }

    static void requireApplied(String waitResult, String replicaUrl, Position position, int timeoutSeconds) {
        if (waitResult == null) {
            throw new IllegalStateException("Replication is not running on " + replicaUrl
                    + ": the server is not a replica or its SQL thread is stopped (see SHOW REPLICA STATUS)");
        }
        if (waitResult.equals(TIMED_OUT)) {
            throw new IllegalStateException("Timed out after " + timeoutSeconds + " s waiting for the replica " + replicaUrl
                    + " to apply the primary's binary log up to " + position.file() + ":" + position.offset());
        }
    }

    static boolean lacksBinaryLogStatus(int vendorCode) {
        return vendorCode == PARSE_ERROR;
    }

    static boolean lacksSourcePosWait(int vendorCode) {
        return vendorCode == NO_DATABASE_SELECTED || vendorCode == FUNCTION_DOES_NOT_EXIST;
    }

    static String withoutCredentials(String text) {
        String withoutPasswords = PASSWORD_PARAMETER.matcher(String.valueOf(text)).replaceAll("$1=***");
        return USER_INFO.matcher(withoutPasswords).replaceAll("$1");
    }

    private static List<List<String>> binaryLogStatus(Connection primary) throws SQLException {
        try {
            return Sql.rows(primary, "SHOW BINARY LOG STATUS");
        } catch (SQLException e) {
            if (!lacksBinaryLogStatus(e.getErrorCode())) {
                throw e;
            }
            return Sql.rows(primary, "SHOW MASTER STATUS");
        }
    }

    private static String applied(Connection replica, Position position, int timeoutSeconds) throws SQLException {
        try {
            return positionWait(replica, "SOURCE_POS_WAIT", position, timeoutSeconds);
        } catch (SQLException e) {
            if (!lacksSourcePosWait(e.getErrorCode())) {
                throw e;
            }
            return positionWait(replica, "MASTER_POS_WAIT", position, timeoutSeconds);
        }
    }

    private static String positionWait(Connection replica, String function, Position position, int timeoutSeconds)
            throws SQLException {
        return Sql.rows(replica, "SELECT " + function + "(?, ?, " + timeoutSeconds + ")", position.file(), position.offset())
                .getFirst().getFirst();
    }
}
