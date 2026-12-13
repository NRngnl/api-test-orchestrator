package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.domain.shard.FeatureKey;
import io.vtz.apitest.domain.shard.ShardSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuiteSplitTest {
    @TempDir
    Path directory;

    @Test
    void coldStartBalancesHeavyAndLightFeaturesByFileSize() throws IOException {
        Path featuresDir = Files.createDirectories(directory.resolve("features"));
        writeSizedFeature(featuresDir.resolve("a.feature"), 20_000);
        writeSizedFeature(featuresDir.resolve("b.feature"), 200);
        writeSizedFeature(featuresDir.resolve("c.feature"), 18_000);
        writeSizedFeature(featuresDir.resolve("d.feature"), 200);

        List<String> shard1 = SuiteSplit.select(List.of(featuresDir.toString()), new ShardSpec(1, 2), null, directory);
        List<String> shard2 = SuiteSplit.select(List.of(featuresDir.toString()), new ShardSpec(2, 2), null, directory);

        assertEquals(List.of("features/a.feature"), shard1);
        assertEquals(List.of("features/c.feature", "features/b.feature", "features/d.feature"), shard2);

        List<String> all = new ArrayList<>();
        all.addAll(shard1);
        all.addAll(shard2);
        assertEquals(
                Set.of("features/a.feature", "features/b.feature", "features/c.feature", "features/d.feature"),
                new TreeSet<>(all));
    }

    @Test
    void partialTimingsCalibrateUnknownFeaturesToMeasuredSecondsScale() throws IOException {
        Path featuresDir = Files.createDirectories(directory.resolve("features"));
        Path knownFast = writeSizedFeature(featuresDir.resolve("a-known-fast.feature"), 1_000);
        Path knownSlow = writeSizedFeature(featuresDir.resolve("b-known-slow.feature"), 10_000);
        writeSizedFeature(featuresDir.resolve("c-new-heavy.feature"), 9_500);
        writeSizedFeature(featuresDir.resolve("d-new-light.feature"), 500);

        Path timingsFile = Files.writeString(directory.resolve("timings.json"), """
                {
                  "%s": 1.0,
                  "%s": 10.0
                }
                """.formatted(
                FeatureKey.of(knownFast, directory),
                FeatureKey.of(knownSlow, directory)));

        List<String> shard1 = SuiteSplit.select(List.of(featuresDir.toString()), new ShardSpec(1, 2), timingsFile, directory);
        List<String> shard2 = SuiteSplit.select(List.of(featuresDir.toString()), new ShardSpec(2, 2), timingsFile, directory);

        assertTrue(shard1.contains("features/b-known-slow.feature"));
        assertFalse(shard1.contains("features/c-new-heavy.feature"));
        assertTrue(shard2.contains("features/c-new-heavy.feature"));
    }

    @Test
    void preservesMeasuredTimingsOverFileSizeWhenAllFeaturesAreKnown() throws IOException {
        Path featuresDir = Files.createDirectories(directory.resolve("features"));
        Path tinySlow = writeSizedFeature(featuresDir.resolve("a-tiny.feature"), 50);
        Path hugeFast1 = writeSizedFeature(featuresDir.resolve("b-huge.feature"), 20_000);
        Path hugeFast2 = writeSizedFeature(featuresDir.resolve("c-huge.feature"), 20_000);

        Path timingsFile = Files.writeString(directory.resolve("timings.json"), """
                {
                  "%s": 90.0,
                  "%s": 1.0,
                  "%s": 1.0
                }
                """.formatted(
                FeatureKey.of(tinySlow, directory),
                FeatureKey.of(hugeFast1, directory),
                FeatureKey.of(hugeFast2, directory)));

        List<String> shard1 = SuiteSplit.select(List.of(featuresDir.toString()), new ShardSpec(1, 2), timingsFile, directory);
        List<String> shard2 = SuiteSplit.select(List.of(featuresDir.toString()), new ShardSpec(2, 2), timingsFile, directory);

        assertEquals(List.of("features/a-tiny.feature"), shard1);
        assertEquals(List.of("features/b-huge.feature", "features/c-huge.feature"), shard2);
    }

    @Test
    void orderLongestFirstSortsByTimingsAndCalibratedSizes() throws IOException {
        Path featuresDir = Files.createDirectories(directory.resolve("features"));
        Path fast = writeSizedFeature(featuresDir.resolve("a-fast.feature"), 1_000);
        Path slowest = writeSizedFeature(featuresDir.resolve("b-slowest.feature"), 200);
        writeSizedFeature(featuresDir.resolve("c-new-medium.feature"), 5_000);

        Path timingsFile = Files.writeString(directory.resolve("timings.json"), """
                {
                  "%s": 1.0,
                  "%s": 30.0
                }
                """.formatted(
                FeatureKey.of(fast, directory),
                FeatureKey.of(slowest, directory)));

        List<String> ordered = SuiteSplit.orderLongestFirst(List.of(featuresDir.toString()), timingsFile, directory);

        assertEquals(
                List.of("features/c-new-medium.feature", "features/b-slowest.feature", "features/a-fast.feature"),
                ordered);
    }

    @Test
    void orderLongestFirstUsesFileSizeWhenNoTimingsFileIsGiven() throws IOException {
        Path featuresDir = Files.createDirectories(directory.resolve("features"));
        writeSizedFeature(featuresDir.resolve("a-small.feature"), 100);
        writeSizedFeature(featuresDir.resolve("b-large.feature"), 10_000);
        writeSizedFeature(featuresDir.resolve("c-medium.feature"), 2_000);

        List<String> ordered = SuiteSplit.orderLongestFirst(List.of(featuresDir.toString()), null, directory);

        assertEquals(
                List.of("features/b-large.feature", "features/c-medium.feature", "features/a-small.feature"),
                ordered);
    }

    @Test
    void orderLongestFirstRejectsClasspathPaths() {
        assertThrows(IllegalArgumentException.class,
                () -> SuiteSplit.orderLongestFirst(List.of("classpath:features"), null, directory));
    }

    private static Path writeSizedFeature(Path path, int payloadBytes) throws IOException {
        String content = "Feature: " + path.getFileName() + "\n" + "x".repeat(payloadBytes);
        return Files.writeString(path, content);
    }
}
