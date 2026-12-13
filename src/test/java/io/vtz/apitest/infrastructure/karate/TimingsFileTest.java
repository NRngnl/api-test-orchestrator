package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.shard.FeatureTimings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class TimingsFileTest {
    @TempDir
    Path directory;

    @Test
    void missingFileReadsAsEmptyTimings() throws IOException {
        assertEquals(Map.of(), TimingsFile.read(directory.resolve("none.json")).seconds());
    }

    @Test
    void mergeWritesSortedKeysWithFixedLayout() throws IOException {
        Path file = directory.resolve("nested/timings.json");

        TimingsFile.merge(file, Map.of("b.feature", 2.5, "a.feature", 1.0));

        assertEquals("{\n  \"a.feature\" : 1.0,\n  \"b.feature\" : 2.5\n}\n", Files.readString(file));
    }

    @Test
    void mergeReplacesRunFeaturesAndKeepsTheOthers() throws IOException {
        Path file = directory.resolve("timings.json");
        Files.writeString(file, "{\"a.feature\": 1.0, \"b.feature\": 2.0}");

        TimingsFile.merge(file, Map.of("b.feature", 7.5, "c.feature", 3.0));

        FeatureTimings merged = TimingsFile.read(file);
        assertEquals(List.of("a.feature", "b.feature", "c.feature"), List.copyOf(merged.seconds().keySet()));
        assertEquals(List.of(1.0, 7.5, 3.0), List.copyOf(merged.seconds().values()));
    }

    @Test
    void repeatedMergeOfTheSameResultsGivesIdenticalBytes() throws IOException {
        Path file = directory.resolve("timings.json");
        Map<String, Double> measured = Map.of("a.feature", 1.25, "b.feature", 2.0);

        TimingsFile.merge(file, measured);
        String first = Files.readString(file);
        TimingsFile.merge(file, measured);

        assertEquals(first, Files.readString(file));
    }

    @Test
    void malformedFileIsReportedAsAnError() throws IOException {
        Path file = Files.writeString(directory.resolve("bad.json"), "[1, 2");

        assertThrows(IOException.class, () -> TimingsFile.read(file));
    }

    @Test
    void concurrentMergesPreserveEveryWorkersTimingsWithoutCorruptingJson() throws Exception {
        Path file = directory.resolve("shared-timings.json");
        int workers = 8;
        int perWorker = 5;
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newFixedThreadPool(workers)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                int worker = w;
                futures.add(executor.submit(() -> {
                    Map<String, Double> measured = new LinkedHashMap<>();
                    for (int i = 0; i < perWorker; i++) {
                        measured.put("w" + worker + "/f" + i + ".feature", worker + (i + 1) * 0.25);
                    }
                    start.await();
                    TimingsFile.merge(file, measured);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        }

        FeatureTimings merged = TimingsFile.read(file);
        assertEquals(workers * perWorker, merged.seconds().size());
        for (int w = 0; w < workers; w++) {
            for (int i = 0; i < perWorker; i++) {
                assertEquals(w + (i + 1) * 0.25, merged.seconds().get("w" + w + "/f" + i + ".feature"));
            }
        }
    }
}
