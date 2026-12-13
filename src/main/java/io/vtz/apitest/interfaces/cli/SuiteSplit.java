package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.domain.shard.FeatureKey;
import io.vtz.apitest.domain.shard.FeatureTimings;
import io.vtz.apitest.domain.shard.ShardPlanner;
import io.vtz.apitest.domain.shard.ShardSpec;
import io.vtz.apitest.domain.test.FeatureRunResult;
import io.vtz.apitest.infrastructure.karate.FeatureFileLocator;
import io.vtz.apitest.infrastructure.karate.TimingsFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

final class SuiteSplit {
    private static final String CLASSPATH_PREFIX = "classpath:";
    private static final String DEFAULT_OUTPUT_DIR = "target/karate-reports";
    private static final Pattern LINE_SELECTOR = Pattern.compile("(?<=\\.feature):\\d+$");
    private static final double MILLIS_PER_SECOND = 1000.0;
    private static final double BYTES_PER_KIB = 1024.0;
    private static final double DEFAULT_BASE_SECONDS = 1.0;

    private record DiscoveredFeatures(Map<String, Long> sizesByKey, FeatureTimings effective) {
    }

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

    static boolean hasClasspathPath(List<String> paths) {
        return paths.stream().anyMatch(entry -> entry.startsWith(CLASSPATH_PREFIX));
    }

    static boolean hasLineSelector(List<String> paths) {
        return paths.stream().anyMatch(entry -> LINE_SELECTOR.matcher(entry).find());
    }

    static void requireFilesystemPaths(List<String> paths, String option) {
        paths.stream().filter(entry -> entry.startsWith(CLASSPATH_PREFIX)).findFirst().ifPresent(entry -> {
            throw new IllegalArgumentException(option + " needs feature files on disk, but got " + entry);
        });
    }

    static List<String> select(List<String> paths, ShardSpec shard, Path timingsFile, Path workingDir) throws IOException {
        requireFilesystemPaths(paths, "--shard");
        DiscoveredFeatures discovered = discover(paths, timingsFile, workingDir);
        return ShardPlanner.select(discovered.sizesByKey().keySet(), discovered.effective(), shard);
    }

    static List<String> orderLongestFirst(List<String> paths, Path timingsFile, Path workingDir) throws IOException {
        requireFilesystemPaths(paths, "feature ordering");
        DiscoveredFeatures discovered = discover(paths, timingsFile, workingDir);
        return ShardPlanner.longestFirst(discovered.sizesByKey().keySet(), discovered.effective());
    }

    private static DiscoveredFeatures discover(List<String> paths, Path timingsFile, Path workingDir) throws IOException {
        List<Path> files = FeatureFileLocator.locate(paths);
        Map<String, Long> sizesByKey = new LinkedHashMap<>(files.size());
        for (Path file : files) {
            sizesByKey.put(FeatureKey.of(file, workingDir), Math.max(1L, Files.size(file)));
        }
        FeatureTimings timings = timingsFile == null ? FeatureTimings.empty() : TimingsFile.read(timingsFile);
        FeatureTimings effective = estimateMissing(sizesByKey, timings);
        return new DiscoveredFeatures(sizesByKey, effective);
    }

    static void writeTimings(Path file, List<FeatureRunResult> features, Path workingDir) throws IOException {
        Map<String, Double> measured = new TreeMap<>();
        features.stream().filter(feature -> feature.path() != null).forEach(feature -> measured.put(
                FeatureKey.of(feature.path(), workingDir), feature.duration().toMillis() / MILLIS_PER_SECOND));
        TimingsFile.merge(file, measured);
    }

    private static FeatureTimings estimateMissing(Map<String, Long> sizesByKey, FeatureTimings timings) {
        if (sizesByKey.isEmpty()) {
            return timings;
        }
        Map<String, Double> known = timings.seconds();
        List<Map.Entry<String, Long>> missing = new ArrayList<>();
        double knownSeconds = 0.0;
        long knownBytes = 0L;
        for (Map.Entry<String, Long> entry : sizesByKey.entrySet()) {
            Double duration = known.get(entry.getKey());
            if (duration != null) {
                knownSeconds += duration;
                knownBytes += entry.getValue();
            } else {
                missing.add(entry);
            }
        }
        if (missing.isEmpty()) {
            return timings;
        }
        Map<String, Double> estimated = new LinkedHashMap<>(missing.size());
        if (known.isEmpty()) {
            for (Map.Entry<String, Long> entry : missing) {
                estimated.put(entry.getKey(), entry.getValue() / BYTES_PER_KIB);
            }
            return new FeatureTimings(estimated);
        }
        if (knownBytes > 0L && knownSeconds > 0.0) {
            double secondsPerByte = knownSeconds / knownBytes;
            for (Map.Entry<String, Long> entry : missing) {
                estimated.put(entry.getKey(), entry.getValue() * secondsPerByte);
            }
            return timings.merge(estimated);
        }
        double medianKnown = medianDouble(known.values());
        double baseSeconds = medianKnown > 0.0 ? medianKnown : DEFAULT_BASE_SECONDS;
        double medianBytes = medianLong(sizesByKey.values());
        for (Map.Entry<String, Long> entry : missing) {
            estimated.put(entry.getKey(), baseSeconds * (entry.getValue() / medianBytes));
        }
        return timings.merge(estimated);
    }

    private static double medianDouble(Collection<Double> values) {
        List<Double> sorted = values.stream().sorted().toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2.0;
    }

    private static double medianLong(Collection<Long> values) {
        List<Long> sorted = values.stream().sorted().toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2.0;
    }
}
