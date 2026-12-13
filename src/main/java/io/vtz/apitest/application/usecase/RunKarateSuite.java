package io.vtz.apitest.application.usecase;

import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.application.service.AppLauncher;
import io.vtz.apitest.application.service.RunningApps;
import io.vtz.apitest.application.service.WorkQueue;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.test.FeatureRunResult;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

public class RunKarateSuite {
    private final KarateRunnerPort karateRunner;
    private final AppLauncher launcher;

    public RunKarateSuite(KarateRunnerPort karateRunner, AppLauncher launcher) {
        this.karateRunner = karateRunner;
        this.launcher = launcher;
    }

    public SuiteOutcome run(TestRunRequest request, List<AppSpec> apps) {
        if (apps.isEmpty()) {
            return new SuiteOutcome(karateRunner.run(request), List.of());
        }
        try (RunningApps running = launcher.start(apps)) {
            return new SuiteOutcome(karateRunner.run(request), running.crashes());
        }
    }

    public SuiteOutcome runQueue(TestRunRequest baseRequest, List<AppSpec> apps, WorkQueue queue) {
        if (apps.isEmpty()) {
            return new SuiteOutcome(runQueueSession(baseRequest, queue), List.of());
        }
        try (RunningApps running = launcher.start(apps)) {
            return new SuiteOutcome(runQueueSession(baseRequest, queue), running.crashes());
        }
    }

    private TestRunResult runQueueSession(TestRunRequest baseRequest, WorkQueue queue) {
        long startNanos = System.nanoTime();
        List<TestRunResult> results = Collections.synchronizedList(new ArrayList<>());
        try (KarateRunnerPort.Session session = karateRunner.openSession(baseRequest)) {
            int threads = baseRequest.threads();
            if (threads <= 1) {
                drainQueue(session, queue, results, new AtomicBoolean(false));
            } else {
                drainQueueInParallel(session, queue, threads, results);
            }
        }
        Duration wallDuration = Duration.ofNanos(Math.max(0L, System.nanoTime() - startNanos));
        return aggregate(results, wallDuration, baseRequest.outputDir());
    }

    private static void drainQueueInParallel(
            KarateRunnerPort.Session session, WorkQueue queue, int threads, List<TestRunResult> results) {
        AtomicBoolean abort = new AtomicBoolean(false);
        Throwable firstFailure = null;
        boolean interrupted = false;
        try (ExecutorService executor = Executors.newFixedThreadPool(
                threads, Thread.ofPlatform().daemon(true).name("ato-queue-worker-", 1).factory())) {
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> drainQueue(session, queue, results, abort)));
            }
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (InterruptedException e) {
                    interrupted = true;
                    abort.set(true);
                    if (firstFailure == null) {
                        firstFailure = new IllegalStateException("Interrupted while running feature queue", e);
                    }
                    futures.forEach(item -> item.cancel(true));
                    executor.shutdownNow();
                    break;
                } catch (ExecutionException e) {
                    abort.set(true);
                    Throwable cause = e.getCause();
                    if (firstFailure == null) {
                        firstFailure = cause;
                    } else if (cause != firstFailure) {
                        firstFailure.addSuppressed(cause);
                    }
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (firstFailure != null) {
            rethrow(firstFailure);
        }
    }

    private static void drainQueue(
            KarateRunnerPort.Session session, WorkQueue queue, List<TestRunResult> results, AtomicBoolean abort) {
        while (!abort.get()) {
            Optional<WorkQueue.ClaimedTask> claimed = queue.claim();
            if (claimed.isEmpty()) {
                return;
            }
            try (WorkQueue.ClaimedTask task = claimed.get()) {
                TestRunResult result = session.runFeature(task.path());
                task.complete();
                if (result != null) {
                    results.add(result);
                }
            } catch (Throwable failure) {
                abort.set(true);
                throw failure;
            }
        }
    }

    private static TestRunResult aggregate(
            List<TestRunResult> results, Duration wallDuration, Path fallbackReportDir) {
        int featureCount = 0;
        int featureFailedCount = 0;
        int scenarioCount = 0;
        int scenarioFailedCount = 0;
        Path reportDir = null;
        List<String> errors = new ArrayList<>();
        List<FeatureRunResult> features = new ArrayList<>();
        for (TestRunResult result : results) {
            featureCount += result.featureCount();
            featureFailedCount += result.featureFailedCount();
            scenarioCount += result.scenarioCount();
            scenarioFailedCount += result.scenarioFailedCount();
            if (reportDir == null && result.reportDir() != null) {
                reportDir = result.reportDir();
            }
            errors.addAll(result.errors());
            features.addAll(result.features());
        }
        return new TestRunResult(
                featureCount,
                featureFailedCount,
                scenarioCount,
                scenarioFailedCount,
                wallDuration,
                reportDir != null ? reportDir : fallbackReportDir,
                errors,
                features);
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException(failure.getMessage(), failure);
    }
}
