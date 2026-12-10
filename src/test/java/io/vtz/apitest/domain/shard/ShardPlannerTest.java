package io.vtz.apitest.domain.shard;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShardPlannerTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 7, 10, 25, 64})
    void everyFeatureLandsInExactlyOneShardForSeveralShardCounts(int size) {
        List<String> keys = features(size);
        FeatureTimings timings = new FeatureTimings(randomDurations(keys, size));

        for (int count = 1; count <= 9; count++) {
            List<String> all = new ArrayList<>();
            for (int index = 1; index <= count; index++) {
                all.addAll(ShardPlanner.select(keys, timings, new ShardSpec(index, count)));
            }
            assertEquals(size, all.size(), "no duplicates for " + size + " features in " + count + " shards");
            assertEquals(new TreeSet<>(keys), new TreeSet<>(all));
        }
    }

    @Test
    void assignmentDoesNotDependOnTheOrderOfTheInput() {
        List<String> keys = features(30);
        FeatureTimings timings = new FeatureTimings(randomDurations(keys, 30));
        List<String> shuffled = new ArrayList<>(keys);
        Collections.shuffle(shuffled, new Random(7));

        for (int index = 1; index <= 4; index++) {
            ShardSpec shard = new ShardSpec(index, 4);
            assertEquals(ShardPlanner.select(keys, timings, shard), ShardPlanner.select(shuffled, timings, shard));
        }
    }

    @Test
    void longestFeaturesAreSpreadFirstAndTheLightestShardTakesTheNext() {
        FeatureTimings timings = new FeatureTimings(Map.of("a", 10.0, "b", 1.0, "c", 1.0, "d", 1.0));
        List<String> keys = List.of("a", "b", "c", "d");

        assertEquals(List.of("a"), ShardPlanner.select(keys, timings, new ShardSpec(1, 2)));
        assertEquals(List.of("b", "c", "d"), ShardPlanner.select(keys, timings, new ShardSpec(2, 2)));
    }

    @Test
    void equalDurationsAreOrderedByPathAndTiesGoToTheLowestShard() {
        List<String> keys = List.of("c", "a", "b", "d");

        assertEquals(List.of("a", "b", "c", "d"), ShardPlanner.longestFirst(keys, FeatureTimings.empty()));
        assertEquals(List.of("a", "c"), ShardPlanner.select(keys, FeatureTimings.empty(), new ShardSpec(1, 2)));
        assertEquals(List.of("b", "d"), ShardPlanner.select(keys, FeatureTimings.empty(), new ShardSpec(2, 2)));
    }

    @Test
    void unknownFeaturesUseTheMedianOfTheKnownOnes() {
        FeatureTimings timings = new FeatureTimings(Map.of("known-long", 100.0, "known-mid", 5.0, "known-short", 1.0));

        assertEquals(List.of("known-long", "known-mid", "unknown", "known-short"),
                ShardPlanner.longestFirst(List.of("unknown", "known-short", "known-mid", "known-long"), timings));
    }

    @Test
    void duplicateInputPathsCountOnce() {
        assertEquals(List.of("a", "b"), ShardPlanner.longestFirst(List.of("b", "a", "b"), FeatureTimings.empty()));
    }

    @Test
    void moreShardsThanFeaturesLeavesTheLastShardsEmpty() {
        assertTrue(ShardPlanner.select(List.of("a", "b"), FeatureTimings.empty(), new ShardSpec(3, 4)).isEmpty());
    }

    private static List<String> features(int size) {
        return IntStream.range(0, size).mapToObj(i -> "features/f" + i + ".feature").toList();
    }

    private static Map<String, Double> randomDurations(List<String> keys, long seed) {
        Random random = new Random(seed);
        Map<String, Double> durations = new HashMap<>();
        keys.stream().filter(key -> random.nextInt(4) != 0).forEach(key -> durations.put(key, random.nextInt(50) / 2.0));
        return durations;
    }
}
