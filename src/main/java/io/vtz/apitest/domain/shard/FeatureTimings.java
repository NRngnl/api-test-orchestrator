package io.vtz.apitest.domain.shard;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

public final class FeatureTimings {
    private static final double DEFAULT_SECONDS = 1.0;

    private final SortedMap<String, Double> seconds;
    private final double median;

    public FeatureTimings(Map<String, Double> seconds) {
        seconds.forEach((path, value) -> {
            if (value == null || value.isNaN() || value.isInfinite() || value < 0) {
                throw new IllegalArgumentException("invalid duration for " + path + ": " + value);
            }
        });
        this.seconds = Collections.unmodifiableSortedMap(new TreeMap<>(seconds));
        this.median = medianOf(this.seconds);
    }

    public static FeatureTimings empty() {
        return new FeatureTimings(Map.of());
    }

    public double estimate(String key) {
        return seconds.getOrDefault(key, median);
    }

    public SortedMap<String, Double> seconds() {
        return seconds;
    }

    public FeatureTimings merge(Map<String, Double> measured) {
        Map<String, Double> merged = new TreeMap<>(seconds);
        merged.putAll(measured);
        return new FeatureTimings(merged);
    }

    private static double medianOf(Map<String, Double> values) {
        List<Double> sorted = values.values().stream().sorted().toList();
        if (sorted.isEmpty()) {
            return DEFAULT_SECONDS;
        }
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
    }
}
