package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.application.service.WorkQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
class FileWorkQueueTest {
    @TempDir
    Path directory;

    @Test
    void claimsTasksInLongestFirstLexicographicalOrderAndTransitionsFilesToDone() throws IOException {
        Path queueDir = directory.resolve("queue");
        List<String> ordered = List.of("slowest.feature", "slow.feature", "medium.feature", "fast.feature");
        FileWorkQueue queue = FileWorkQueue.open(queueDir, "1", ordered);

        assertTrue(Files.exists(queueDir.resolve(".initialized")));
        assertTrue(Files.exists(queueDir.resolve("000001.todo")));
        assertTrue(Files.exists(queueDir.resolve("000004.todo")));

        List<String> claimedOrder = new ArrayList<>();
        while (true) {
            Optional<WorkQueue.ClaimedTask> claimed = queue.claim();
            if (claimed.isEmpty()) {
                break;
            }
            try (WorkQueue.ClaimedTask task = claimed.get()) {
                claimedOrder.add(task.path());
                assertEquals(1, countBySuffix(queueDir, ".running"));
                task.complete();
            }
        }

        assertEquals(ordered, claimedOrder);
        assertEquals(0, countBySuffix(queueDir, ".todo"));
        assertEquals(0, countBySuffix(queueDir, ".running"));
        assertEquals(4, countBySuffix(queueDir, ".w1.done"));
    }

    @Test
    void concurrentWorkersClaimEveryTaskExactlyOnceWithNoDuplicatesOrLostTasks() throws Exception {
        Path queueDir = directory.resolve("shared-queue");
        List<String> tasks = IntStream.rangeClosed(1, 20)
                .mapToObj(i -> String.format("features/f-%02d.feature", i))
                .toList();
        FileWorkQueue.open(queueDir, "init", tasks);

        int workers = 4;
        CountDownLatch start = new CountDownLatch(1);
        List<String> claimed = new CopyOnWriteArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(workers)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 1; w <= workers; w++) {
                String workerId = Integer.toString(w);
                futures.add(executor.submit(() -> {
                    FileWorkQueue queue = FileWorkQueue.open(queueDir, workerId, () -> {
                        throw new AssertionError("already initialized");
                    });
                    start.await();
                    while (true) {
                        Optional<WorkQueue.ClaimedTask> next = queue.claim();
                        if (next.isEmpty()) {
                            return null;
                        }
                        try (WorkQueue.ClaimedTask task = next.get()) {
                            claimed.add(task.path());
                            task.complete();
                        }
                    }
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        }

        assertEquals(20, claimed.size());
        assertEquals(new TreeSet<>(tasks), new TreeSet<>(claimed));
        assertEquals(0, countBySuffix(queueDir, ".todo"));
        assertEquals(0, countBySuffix(queueDir, ".running"));
        assertEquals(20, countBySuffix(queueDir, ".done"));
    }

    @Test
    void concurrentInitializersInitializeTheQueueIdempotentlyOnce() throws Exception {
        Path queueDir = directory.resolve("race-init");
        List<String> tasks = IntStream.rangeClosed(1, 10)
                .mapToObj(i -> String.format("f-%02d.feature", i))
                .toList();
        AtomicInteger initCalls = new AtomicInteger();
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        List<String> claimed = new CopyOnWriteArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 1; i <= threads; i++) {
                String workerId = Integer.toString(i);
                futures.add(executor.submit(() -> {
                    start.await();
                    FileWorkQueue queue = FileWorkQueue.open(queueDir, workerId, () -> {
                        initCalls.incrementAndGet();
                        return tasks;
                    });
                    while (true) {
                        Optional<WorkQueue.ClaimedTask> next = queue.claim();
                        if (next.isEmpty()) {
                            return null;
                        }
                        try (WorkQueue.ClaimedTask task = next.get()) {
                            claimed.add(task.path());
                            task.complete();
                        }
                    }
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        }

        assertEquals(1, initCalls.get());
        assertEquals(10, claimed.size());
        assertEquals(Set.copyOf(tasks), Set.copyOf(claimed));
        assertTrue(Files.exists(queueDir.resolve(".initialized")));
    }

    @Test
    void closingUncompletedTaskLeavesNoRunningFileBehind() throws IOException {
        Path queueDir = directory.resolve("aborted");
        FileWorkQueue queue = FileWorkQueue.open(queueDir, "3", List.of("a.feature"));

        try (WorkQueue.ClaimedTask task = queue.claim().orElseThrow()) {
            assertEquals("a.feature", task.path());
            assertTrue(Files.exists(queueDir.resolve("000001.w3.running")));
        }

        assertFalse(Files.exists(queueDir.resolve("000001.w3.running")));
        assertTrue(Files.exists(queueDir.resolve("000001.w3.failed")));
        assertTrue(queue.claim().isEmpty());
    }

    @Test
    void emptyFeatureListInitializesCleanlyAndClaimsNothing() throws IOException {
        Path queueDir = directory.resolve("empty");
        FileWorkQueue queue = FileWorkQueue.open(queueDir, "1", List.of());

        assertTrue(Files.exists(queueDir.resolve(".initialized")));
        assertTrue(queue.claim().isEmpty());
    }

    private static long countBySuffix(Path dir, String suffix) throws IOException {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.filter(path -> path.getFileName().toString().endsWith(suffix)).count();
        }
    }
}
