package io.vtz.apitest.domain.shard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

public final class ShardPlanner {
    private ShardPlanner() {
    }

    public static List<String> longestFirst(Collection<String> keys, FeatureTimings timings) {
        Comparator<String> byDurationDescending = (a, b) -> Double.compare(timings.estimate(b), timings.estimate(a));
        return keys.stream()
                .distinct()
                .sorted(byDurationDescending.thenComparing(Comparator.naturalOrder()))
                .toList();
    }

    public static List<String> select(Collection<String> keys, FeatureTimings timings, ShardSpec shard) {
        double[] load = new double[shard.count()];
        List<String> selected = new ArrayList<>();
        for (String key : longestFirst(keys, timings)) {
            int lightest = lightest(load);
            load[lightest] += timings.estimate(key);
            if (lightest == shard.index() - 1) {
                selected.add(key);
            }
        }
        return selected;
    }

    private static int lightest(double[] load) {
        int lightest = 0;
        for (int i = 1; i < load.length; i++) {
            if (load[i] < load[lightest]) {
                lightest = i;
            }
        }
        return lightest;
    }
}
