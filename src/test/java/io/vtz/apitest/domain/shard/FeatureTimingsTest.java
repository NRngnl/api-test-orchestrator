package io.vtz.apitest.domain.shard;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FeatureTimingsTest {
    @Test
    void unknownFeatureGetsTheMedianOfAnOddCount() {
        FeatureTimings timings = new FeatureTimings(Map.of("a", 9.0, "b", 1.0, "c", 4.0));

        assertEquals(4.0, timings.estimate("unknown"));
        assertEquals(9.0, timings.estimate("a"));
    }

    @Test
    void unknownFeatureGetsTheMeanOfTheMiddlePairForAnEvenCount() {
        FeatureTimings timings = new FeatureTimings(Map.of("a", 1.0, "b", 2.0, "c", 10.0, "d", 100.0));

        assertEquals(6.0, timings.estimate("unknown"));
    }

    @Test
    void emptyTimingsEstimateOneSecond() {
        assertEquals(1.0, FeatureTimings.empty().estimate("anything"));
    }

    @Test
    void mergeReplacesMeasuredEntriesAndKeepsTheOthers() {
        FeatureTimings merged = new FeatureTimings(Map.of("a", 1.0, "b", 2.0)).merge(Map.of("b", 5.0, "c", 3.0));

        assertEquals(List.of("a", "b", "c"), List.copyOf(merged.seconds().keySet()));
        assertEquals(List.of(1.0, 5.0, 3.0), List.copyOf(merged.seconds().values()));
    }

    @Test
    void rejectsNegativeAndNonFiniteDurations() {
        assertThrows(IllegalArgumentException.class, () -> new FeatureTimings(Map.of("a", -1.0)));
        assertThrows(IllegalArgumentException.class, () -> new FeatureTimings(Map.of("a", Double.NaN)));
        assertThrows(IllegalArgumentException.class, () -> new FeatureTimings(Map.of("a", Double.POSITIVE_INFINITY)));
    }
}
