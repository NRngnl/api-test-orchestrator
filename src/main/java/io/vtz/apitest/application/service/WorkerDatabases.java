package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.WorkerDatabasePort;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;

import java.util.List;

public final class WorkerDatabases implements AutoCloseable {
    private final WorkerDatabasePort port;
    private final DatabaseNames names;
    private final List<LogicalDatabase> databases;

    public WorkerDatabases(WorkerDatabasePort port, DatabaseNames names, List<LogicalDatabase> databases) {
        this.port = port;
        this.names = names;
        this.databases = List.copyOf(databases);
    }

    public void prepare() {
        names.requireWorker();
        for (LogicalDatabase database : databases) {
            port.provision(database, names);
        }
        if (!databases.isEmpty()) {
            port.awaitReplica();
        }
    }

    public void drop() {
        names.workerDatabases().forEach(port::drop);
    }

    @Override
    public void close() {
        port.close();
    }
}
