package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.port.DatabasePort;
import io.vtz.apitest.domain.db.InsertResult;

import java.util.List;
import java.util.Map;

public final class QualifierRewritingDatabase implements DatabasePort {
    private final DatabasePort delegate;
    private final Map<String, String> physicalByLogical;

    public QualifierRewritingDatabase(DatabasePort delegate, Map<String, String> physicalByLogical) {
        this.delegate = delegate;
        this.physicalByLogical = Map.copyOf(physicalByLogical);
    }

    @Override
    public InsertResult insertSafe(String table, Map<String, Object> row, List<String> ignoreKeys) {
        return delegate.insertSafe(table, row, ignoreKeys);
    }

    @Override
    public int execute(String sql, List<Object> params) {
        return delegate.execute(SqlQualifierRewriter.replaceQualifiers(sql, physicalByLogical), params);
    }

    @Override
    public List<Map<String, Object>> query(String sql, List<Object> params) {
        return delegate.query(SqlQualifierRewriter.replaceQualifiers(sql, physicalByLogical), params);
    }

    @Override
    public void truncateTable(String table) {
        delegate.truncateTable(table);
    }

    @Override
    public void close() {
        delegate.close();
    }
}
