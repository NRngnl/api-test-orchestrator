package io.vtz.apitest.application.service;

import io.vtz.apitest.domain.db.FixturePolicy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

public class FixtureRowPreparer {
    private final FixturePolicy policy;
    private final IntFunction<String> stringFactory;

    public FixtureRowPreparer(FixturePolicy policy, IntFunction<String> stringFactory) {
        this.policy = policy == null ? FixturePolicy.none() : policy;
        this.stringFactory = stringFactory;
    }

    public Map<String, Object> prepare(String table, Map<String, Object> row, List<String> ignoreKeys) {
        Map<String, Object> defaults = policy.defaults();
        Map<String, Object> perTable = policy.tableDefaults().get(table);
        int estimatedSize = defaults.size()
                + (perTable == null ? 0 : perTable.size())
                + (row == null ? 0 : row.size())
                + policy.generatedStringColumns().size();
        Map<String, Object> values = LinkedHashMap.newLinkedHashMap(estimatedSize);
        for (Map.Entry<String, FixturePolicy.GeneratedStringColumn> entry : policy.generatedStringColumns().entrySet()) {
            FixturePolicy.GeneratedStringColumn generated = entry.getValue();
            if (generated.tables().contains(table)) {
                values.put(entry.getKey(), stringFactory.apply(generated.length()));
            }
        }
        if (!defaults.isEmpty()) {
            values.putAll(defaults);
        }
        if (perTable != null && !perTable.isEmpty()) {
            values.putAll(perTable);
        }
        if (row != null && !row.isEmpty()) {
            values.putAll(row);
        }
        if (ignoreKeys != null && !ignoreKeys.isEmpty()) {
            for (String key : ignoreKeys) {
                values.remove(key);
            }
        }
        return values;
    }
}
