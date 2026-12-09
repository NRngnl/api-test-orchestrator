package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.domain.shard.FeatureKey;
import io.vtz.apitest.domain.shard.FeatureTimings;
import io.vtz.apitest.domain.shard.ShardPlanner;
import io.vtz.apitest.domain.shard.ShardSpec;
import io.vtz.apitest.domain.test.FeatureRunResult;
import io.vtz.apitest.infrastructure.karate.FeatureFileLocator;
import io.vtz.apitest.infrastructure.karate.TimingsFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class SuiteSplit {
    private static final String CLASSPATH_PREFIX = "classpath:";
    private static final String DEFAULT_OUTPUT_DIR = "target/karate-reports";
    private static final double MILLIS_PER_SECOND = 1000.0;

    private SuiteSplit() {
    }

    static String outputDir(String base, ShardSpec shard, Integer worker) {
        List<String> parts = new ArrayList<>();
        if (shard != null) {
            parts.add(shard.label());
        }
        if (worker != null) {
            parts.add("worker-" + worker);
        }
        if (parts.isEmpty()) {
            return base;
        }
        String root = base == null || base.isBlank() ? DEFAULT_OUTPUT_DIR : base;
        return Path.of(root).resolve(String.join("-", parts)).toString();
    }

    static List<String> select(List<String> paths, ShardSpec shard, Path timingsFile, Path workingDir) throws IOException {
        paths.stream().filter(entry -> entry.startsWith(CLASSPATH_PREFIX)).findFirst().ifPresent(entry -> {
            throw new IllegalArgumentException("--shard needs feature files on disk, but got " + entry);
        });
        List<String> keys = FeatureFileLocator.locate(paths).stream()
                .map(file -> FeatureKey.of(file, workingDir))
                .toList();
        FeatureTimings timings = timingsFile == null ? FeatureTimings.empty() : TimingsFile.read(timingsFile);
        return ShardPlanner.select(keys, timings, shard);
    }

    static void writeTimings(Path file, List<FeatureRunResult> features, Path workingDir) throws IOException {
        Map<String, Double> measured = new TreeMap<>();
        features.stream().filter(feature -> feature.path() != null).forEach(feature -> measured.put(
                FeatureKey.of(feature.path(), workingDir), feature.duration().toMillis() / MILLIS_PER_SECOND));
        TimingsFile.merge(file, measured);
    }
}
