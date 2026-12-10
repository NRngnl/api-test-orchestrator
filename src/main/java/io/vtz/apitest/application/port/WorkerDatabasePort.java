package io.vtz.apitest.application.port;

import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;

public interface WorkerDatabasePort extends AutoCloseable {
    void provision(LogicalDatabase database, DatabaseNames names);

    void awaitReplica();

    void drop(String workerName);

    @Override
    void close();
}
