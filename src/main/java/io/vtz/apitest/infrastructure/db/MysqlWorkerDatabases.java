package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.port.WorkerDatabasePort;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.db.LogicalDatabase;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.Set;

public final class MysqlWorkerDatabases implements WorkerDatabasePort {
    private static final int TEMPLATE_LOCK_TIMEOUT_SECONDS = 600;
    private static final int WORKER_LOCK_TIMEOUT_SECONDS = 0;
    private static final int REPLICA_WAIT_TIMEOUT_SECONDS = 60;
    private static final String SESSION_LIVES_LONG = "SET SESSION wait_timeout = 31536000";

    private final DatabaseTarget setup;
    private final DatabaseTarget replica;
    private final int replicaWaitTimeoutSeconds;
    private final Set<String> heldWorkerLocks = new HashSet<>();
    private Connection lockConnection;

    public MysqlWorkerDatabases(DatabaseTarget setup) {
        this(setup, null);
    }

    public MysqlWorkerDatabases(DatabaseTarget setup, DatabaseTarget replica) {
        this(setup, replica, REPLICA_WAIT_TIMEOUT_SECONDS);
    }

    MysqlWorkerDatabases(DatabaseTarget setup, DatabaseTarget replica, int replicaWaitTimeoutSeconds) {
        this.setup = setup;
        this.replica = replica;
        this.replicaWaitTimeoutSeconds = replicaWaitTimeoutSeconds;
    }

    @Override
    public void provision(LogicalDatabase database, DatabaseNames names) {
        String workerName = names.physical(database.name());
        requireWorkerName(workerName);
        String lock = "ato:" + database.name();
        String template = names.template(database.name());
        try {
            holdWorker(workerName);
            try (Connection lockSession = open()) {
                Sql.execute(lockSession, "SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED");
                if (!acquire(lockSession, lock, TEMPLATE_LOCK_TIMEOUT_SECONDS)) {
                    throw new IllegalStateException(
                            "Timed out after " + TEMPLATE_LOCK_TIMEOUT_SECONDS + " s waiting for lock " + lock);
                }
                boolean lockHeld = true;
                boolean shareHeld = false;
                try {
                    TemplateLoader.ensureCurrent(lockSession, this::open, database, names);
                    lockSession.setAutoCommit(false);
                    Sql.rows(lockSession,
                            "SELECT source_hash FROM " + TemplateLoader.RECORDS
                                    + " WHERE template_name = ? LOCK IN SHARE MODE",
                            template);
                    shareHeld = true;
                    release(lockSession, lock);
                    lockHeld = false;
                    try (Connection session = open()) {
                        SchemaCloner.clone(session, template, workerName, names.physicalByTemplate());
                    }
                } finally {
                    if (shareHeld) {
                        commitQuietly(lockSession);
                    }
                    if (lockHeld) {
                        releaseQuietly(lockSession, lock);
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to create " + workerName + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void awaitReplica() {
        if (replica == null) {
            return;
        }
        String replicaUrl = ReplicaCatchUp.withoutCredentials(replica.jdbcUrl());
        try (Connection replicaSession = openReplica(replicaUrl); Connection primarySession = open()) {
            ReplicaCatchUp.await(primarySession, replicaSession, replicaUrl, replicaWaitTimeoutSeconds);
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "Failed to read the primary's binary log position or wait for the replica " + replicaUrl + ": " + ReplicaCatchUp.withoutCredentials(e.getMessage()), e);
        }
    }

    @Override
    public synchronized void drop(String workerName) {
        requireWorkerName(workerName);
        try {
            Connection session = holdWorker(workerName);
            Sql.execute(session, "SET SESSION FOREIGN_KEY_CHECKS = 0");
            Sql.execute(session, "DROP DATABASE IF EXISTS " + Sql.quote(workerName));
            releaseWorker(workerName);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to drop " + workerName + ": " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized void close() {
        closeQuietly(lockConnection);
        lockConnection = null;
        heldWorkerLocks.clear();
    }

    private synchronized Connection holdWorker(String workerName) throws SQLException {
        if (heldWorkerLocks.contains(workerName) && lockConnection != null) {
            return lockConnection;
        }
        Connection session = ensureLockConnection();
        boolean acquired;
        try {
            acquired = acquire(session, workerLockName(workerName), WORKER_LOCK_TIMEOUT_SECONDS);
        } catch (SQLException | RuntimeException e) {
            closeLockIfUnused();
            throw e;
        }
        if (!acquired) {
            closeLockIfUnused();
            throw new IllegalStateException("Another process is using " + workerName
                    + ". Use another --worker number, or wait for that process to end");
        }
        heldWorkerLocks.add(workerName);
        return session;
    }

    private Connection ensureLockConnection() throws SQLException {
        if (lockConnection != null) {
            return lockConnection;
        }
        Connection session = open();
        try {
            Sql.execute(session, SESSION_LIVES_LONG);
        } catch (SQLException | RuntimeException e) {
            closeQuietly(session);
            throw e;
        }
        lockConnection = session;
        return session;
    }

    private void closeLockIfUnused() {
        if (heldWorkerLocks.isEmpty() && lockConnection != null) {
            Connection session = lockConnection;
            lockConnection = null;
            closeQuietly(session);
        }
    }

    private synchronized void releaseWorker(String workerName) throws SQLException {
        if (!heldWorkerLocks.remove(workerName)) {
            return;
        }
        if (lockConnection == null) {
            return;
        }
        try {
            release(lockConnection, workerLockName(workerName));
        } finally {
            closeLockIfUnused();
        }
    }

    private Connection openReplica(String replicaUrl) {
        try {
            return open(replica);
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "Cannot connect to the replica " + replicaUrl + ": " + ReplicaCatchUp.withoutCredentials(e.getMessage()), e);
        }
    }

    private Connection open() throws SQLException {
        if (setup == null) {
            throw new IllegalStateException("mysql.jdbcUrl is required to create or drop worker databases");
        }
        return open(setup);
    }

    private static Connection open(DatabaseTarget target) throws SQLException {
        return DriverManager.getConnection(target.jdbcUrl(), connectionProperties(target));
    }

    static Properties connectionProperties(DatabaseTarget target) {
        Properties properties = new Properties();
        properties.setProperty("allowMultiQueries", "true");
        properties.setProperty("useLocalSessionState", "true");
        properties.setProperty("maintainTimeStats", "false");
        if (target.username() != null) {
            properties.setProperty("user", target.username());
        }
        if (target.password() != null) {
            properties.setProperty("password", target.password());
        }
        return properties;
    }

    private static boolean acquire(Connection connection, String lock, int timeoutSeconds) throws SQLException {
        return Sql.firstColumn(connection, "SELECT GET_LOCK(?, " + timeoutSeconds + ")", lock).equals(List.of("1"));
    }

    private static void release(Connection connection, String lock) throws SQLException {
        Sql.rows(connection, "SELECT RELEASE_LOCK(?)", lock);
    }

    private static void releaseQuietly(Connection connection, String lock) {
        try {
            release(connection, lock);
        } catch (SQLException e) {
            System.err.println("[engine:warn] could not release template lock " + lock + ": " + e.getMessage());
        }
    }

    private static void commitQuietly(Connection connection) {
        try {
            connection.commit();
        } catch (SQLException e) {
            System.err.println("[engine:warn] could not release template share lock: " + e.getMessage());
        }
    }

    private static String workerLockName(String workerName) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(workerName.getBytes(StandardCharsets.UTF_8));
            return "ato:w:" + HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            System.err.println("[engine:warn] could not close a worker database session: " + e.getMessage());
        }
    }

    private static void requireWorkerName(String name) {
        if (name == null || !DatabaseNames.WORKER_DATABASE.matcher(name).matches()) {
            throw new IllegalArgumentException("Not a worker database name: " + name);
        }
    }
}
