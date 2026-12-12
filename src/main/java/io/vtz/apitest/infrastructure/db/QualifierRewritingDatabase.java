package io.vtz.apitest.infrastructure.db;

import io.vtz.apitest.application.port.DatabasePort;
import io.vtz.apitest.domain.db.InsertResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class QualifierRewritingDatabase implements DatabasePort {
    static final int REWRITE_CACHE_LIMIT = 512;
    private static final int MAX_CACHED_SQL_LENGTH = 8192;

    private final DatabasePort delegate;
    private final Map<String, String> physicalByLogical;
    private final Map<String, String> rewriteCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > REWRITE_CACHE_LIMIT;
        }
    };

    public QualifierRewritingDatabase(DatabasePort delegate, Map<String, String> physicalByLogical) {
        this.delegate = delegate;
        this.physicalByLogical = Map.copyOf(physicalByLogical);
    }

    @Override
    public InsertResult insertSafe(String table, Map<String, Object> row, List<String> ignoreKeys) {
        return delegate.insertSafe(table, row, ignoreKeys);
    }

    @Override
    public List<InsertResult> insertRows(String table, List<Map<String, Object>> rows) {
        return delegate.insertRows(table, rows);
    }

    @Override
    public int execute(String sql, List<Object> params) {
        return delegate.execute(rewrite(sql), params);
    }

    @Override
    public List<Map<String, Object>> query(String sql, List<Object> params) {
        return delegate.query(rewrite(sql), params);
    }

    @Override
    public void truncateTable(String table) {
        delegate.truncateTable(table);
    }

    @Override
    public void truncateTables(List<String> tables) {
        delegate.truncateTables(tables);
    }

    @Override
    public void close() {
        delegate.close();
    }

    private String rewrite(String sql) {
        if (physicalByLogical.isEmpty() || sql == null || sql.indexOf('.') < 0) {
            return sql;
        }
        if (sql.length() > MAX_CACHED_SQL_LENGTH) {
            return SqlQualifierRewriter.replaceQualifiers(sql, physicalByLogical);
        }
        synchronized (rewriteCache) {
            String cached = rewriteCache.get(sql);
            if (cached != null) {
                return cached;
            }
        }
        String rewritten = SqlQualifierRewriter.replaceQualifiers(sql, physicalByLogical);
        synchronized (rewriteCache) {
            rewriteCache.put(sql, rewritten);
        }
        return rewritten;
    }
}
