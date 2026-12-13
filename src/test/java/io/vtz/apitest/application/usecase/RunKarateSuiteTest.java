package io.vtz.apitest.application.usecase;

import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.application.service.AppStartException;
import io.vtz.apitest.application.service.FakeApps;
import io.vtz.apitest.application.service.WorkQueue;
import io.vtz.apitest.domain.app.AppCrash;
import io.vtz.apitest.domain.test.FeatureRunResult;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.vtz.apitest.application.service.FakeApps.app;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
class RunKarateSuiteTest {
    private static final TestRunRequest REQUEST = new TestRunRequest(
            null, null, null, null, null, 1, false, false, false, false, null, null);

    private final FakeApps fake = new FakeApps();

    @Test
    void startsAppsBeforeKarateAndStopsThemAfter() {
        KarateRunnerPort karate = request -> {
            fake.log.add("karate");
            return result(0);
        };

        SuiteOutcome outcome = new RunKarateSuite(karate, fake.launcher()).run(REQUEST, List.of(app("orders")));

        assertTrue(outcome.passed());
        assertTrue(fake.indexOf("ready:orders") < fake.indexOf("karate"));
        assertTrue(fake.indexOf("karate") < fake.indexOf("stop:orders"));
    }

    @Test
    void appCrashDuringTheRunFailsTheOutcomeEvenWhenKaratePassed() {
        KarateRunnerPort karate = request -> {
            fake.exited.put("billing", 9);
            return result(0);
        };

        SuiteOutcome outcome = new RunKarateSuite(karate, fake.launcher())
                .run(REQUEST, List.of(app("orders"), app("billing")));

        assertTrue(outcome.result().passed());
        assertFalse(outcome.passed());
        assertEquals(List.of(new AppCrash("billing", 9)), outcome.crashes());
    }

    @Test
    void failedScenariosFailTheOutcome() {
        SuiteOutcome outcome = new RunKarateSuite(request -> result(1), fake.launcher()).run(REQUEST, List.of(app("orders")));

        assertFalse(outcome.passed());
        assertEquals(List.of(), outcome.crashes());
    }

    @Test
    void karateDoesNotRunWhenAnAppFailsToStart() {
        AtomicInteger runs = new AtomicInteger();
        fake.healthy = name -> false;
        fake.exited.put("orders", 2);

        assertThrows(AppStartException.class, () -> new RunKarateSuite(request -> {
            runs.incrementAndGet();
            return result(0);
        }, fake.launcher()).run(REQUEST, List.of(app("orders"))));

        assertEquals(0, runs.get());
    }

    @Test
    void appsAreStoppedWhenKarateThrows() {
        KarateRunnerPort karate = request -> {
            throw new IllegalStateException("engine broke");
        };

        assertThrows(IllegalStateException.class,
                () -> new RunKarateSuite(karate, fake.launcher()).run(REQUEST, List.of(app("orders"))));

        assertTrue(fake.log.contains("stop:orders"));
    }

    @Test
    void runsKarateAloneWithoutApps() {
        SuiteOutcome outcome = new RunKarateSuite(request -> result(0), fake.launcher()).run(REQUEST, List.of());

        assertTrue(outcome.passed());
        assertEquals(List.of(), fake.log);
    }

    @Test
    void shutdownDuringTheRunStopsEachAppOnce() {
        KarateRunnerPort karate = request -> {
            fake.shutdownActions.getFirst().run();
            return result(0);
        };

        new RunKarateSuite(karate, fake.launcher()).run(REQUEST, List.of(app("orders")));

        assertEquals(1, fake.log.stream().filter("stop:orders"::equals).count());
    }

    @Test
    void shutdownActionIsUnregisteredAfterANormalRun() {
        new RunKarateSuite(request -> result(0), fake.launcher()).run(REQUEST, List.of(app("orders")));

        assertEquals(List.of(), fake.shutdownActions);
        assertEquals(1, fake.log.stream().filter("stop:orders"::equals).count());
    }

    @Test
    void runQueueStartsAppsOnceOpensAndClosesOneSessionAndAggregatesResults() {
        AtomicInteger sessionsOpened = new AtomicInteger();
        AtomicInteger sessionsClosed = new AtomicInteger();
        AtomicInteger completedTasks = new AtomicInteger();
        List<String> executed = new CopyOnWriteArrayList<>();
        Queue<String> pending = new ConcurrentLinkedQueue<>(List.of("a.feature", "b.feature", "c.feature"));
        Path reportDir = Path.of("out/reports");
        KarateRunnerPort karate = new KarateRunnerPort() {
            @Override
            public TestRunResult run(TestRunRequest request) {
                throw new AssertionError("runQueue must use openSession");
            }

            @Override
            public Session openSession(TestRunRequest baseRequest) {
                sessionsOpened.incrementAndGet();
                fake.log.add("session:open");
                return new Session() {
                    @Override
                    public TestRunResult runFeature(String featurePath) {
                        executed.add(featurePath);
                        boolean failing = featurePath.equals("b.feature");
                        FeatureRunResult feature = new FeatureRunResult(
                                featurePath, 2, failing ? 1 : 2, failing ? 1 : 0, Duration.ofMillis(200), Path.of(featurePath));
                        return new TestRunResult(
                                1,
                                failing ? 1 : 0,
                                2,
                                failing ? 1 : 0,
                                Duration.ofMillis(200),
                                reportDir,
                                failing ? List.of("b.feature failed") : List.of(),
                                List.of(feature));
                    }

                    @Override
                    public void close() {
                        sessionsClosed.incrementAndGet();
                        fake.log.add("session:close");
                    }
                };
            }
        };
        WorkQueue queue = () -> {
            String next = pending.poll();
            if (next == null) {
                return Optional.empty();
            }
            return Optional.of(new WorkQueue.ClaimedTask() {
                @Override
                public String path() {
                    return next;
                }

                @Override
                public void complete() {
                    completedTasks.incrementAndGet();
                }
            });
        };

        SuiteOutcome outcome = new RunKarateSuite(karate, fake.launcher())
                .runQueue(REQUEST, List.of(app("orders")), queue);

        assertFalse(outcome.passed());
        assertEquals(List.of(), outcome.crashes());
        assertEquals(1, sessionsOpened.get());
        assertEquals(1, sessionsClosed.get());
        assertEquals(3, completedTasks.get());
        assertEquals(List.of("a.feature", "b.feature", "c.feature"), executed);
        assertEquals(1, fake.log.stream().filter("ready:orders"::equals).count());
        assertEquals(1, fake.log.stream().filter("stop:orders"::equals).count());
        assertTrue(fake.indexOf("ready:orders") < fake.indexOf("session:open"));
        assertTrue(fake.indexOf("session:close") < fake.indexOf("stop:orders"));

        TestRunResult aggregated = outcome.result();
        assertEquals(3, aggregated.featureCount());
        assertEquals(1, aggregated.featureFailedCount());
        assertEquals(6, aggregated.scenarioCount());
        assertEquals(1, aggregated.scenarioFailedCount());
        assertEquals(reportDir, aggregated.reportDir());
        assertEquals(List.of("b.feature failed"), aggregated.errors());
        assertEquals(3, aggregated.features().size());
        assertFalse(aggregated.duration().isNegative());
    }

    @Test
    void runQueueWithEmptyQueueReturnsPassingEmptyResultAndClosesSession() {
        AtomicInteger sessionsOpened = new AtomicInteger();
        AtomicInteger sessionsClosed = new AtomicInteger();
        Path outputDir = Path.of("out/empty");
        TestRunRequest request = new TestRunRequest(
                null, null, null, null, outputDir, 1, false, false, false, false, null, null);
        KarateRunnerPort karate = new KarateRunnerPort() {
            @Override
            public TestRunResult run(TestRunRequest r) {
                throw new AssertionError("runQueue must use openSession");
            }

            @Override
            public Session openSession(TestRunRequest baseRequest) {
                sessionsOpened.incrementAndGet();
                return new Session() {
                    @Override
                    public TestRunResult runFeature(String featurePath) {
                        throw new AssertionError("should not run any feature");
                    }

                    @Override
                    public void close() {
                        sessionsClosed.incrementAndGet();
                    }
                };
            }
        };

        SuiteOutcome outcome = new RunKarateSuite(karate, fake.launcher())
                .runQueue(request, List.of(), Optional::empty);

        assertTrue(outcome.passed());
        assertEquals(1, sessionsOpened.get());
        assertEquals(1, sessionsClosed.get());
        assertEquals(0, outcome.result().featureCount());
        assertEquals(0, outcome.result().featureFailedCount());
        assertEquals(0, outcome.result().scenarioCount());
        assertEquals(0, outcome.result().scenarioFailedCount());
        assertEquals(outputDir, outcome.result().reportDir());
        assertEquals(List.of(), outcome.result().errors());
        assertEquals(List.of(), outcome.result().features());
    }

    @Test
    void runQueueWithMultipleThreadsDrainsConcurrentlyThroughOneSharedSession() {
        TestRunRequest parallelRequest = new TestRunRequest(
                null, null, null, null, Path.of("out/parallel"), 3, false, false, false, false, null, null);
        Queue<String> pending = new ConcurrentLinkedQueue<>(
                List.of("f1.feature", "f2.feature", "f3.feature", "f4.feature", "f5.feature", "f6.feature"));
        CountDownLatch threeRunning = new CountDownLatch(3);
        AtomicInteger sessionsOpened = new AtomicInteger();
        AtomicInteger sessionsClosed = new AtomicInteger();
        List<String> executed = new CopyOnWriteArrayList<>();
        KarateRunnerPort karate = new KarateRunnerPort() {
            @Override
            public TestRunResult run(TestRunRequest r) {
                throw new AssertionError("runQueue must use openSession");
            }

            @Override
            public Session openSession(TestRunRequest baseRequest) {
                sessionsOpened.incrementAndGet();
                return new Session() {
                    @Override
                    public TestRunResult runFeature(String featurePath) {
                        threeRunning.countDown();
                        try {
                            assertTrue(threeRunning.await(10, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(e);
                        }
                        executed.add(featurePath);
                        FeatureRunResult feature = new FeatureRunResult(
                                featurePath, 1, 1, 0, Duration.ofMillis(50), Path.of(featurePath));
                        return new TestRunResult(1, 0, 1, 0, Duration.ofMillis(50), null, List.of(), List.of(feature));
                    }

                    @Override
                    public void close() {
                        sessionsClosed.incrementAndGet();
                    }
                };
            }
        };
        WorkQueue queue = () -> Optional.ofNullable(pending.poll()).map(path -> () -> path);

        SuiteOutcome outcome = new RunKarateSuite(karate, fake.launcher())
                .runQueue(parallelRequest, List.of(), queue);

        assertTrue(outcome.passed());
        assertEquals(1, sessionsOpened.get());
        assertEquals(1, sessionsClosed.get());
        assertEquals(6, outcome.result().featureCount());
        assertEquals(6, outcome.result().scenarioCount());
        assertEquals(Set.of("f1.feature", "f2.feature", "f3.feature", "f4.feature", "f5.feature", "f6.feature"),
                Set.copyOf(executed));
    }

    @Test
    void runQueueStopsAppsClosesSessionAndClosesTaskWhenFeatureExecutionThrows() {
        AtomicBoolean sessionClosed = new AtomicBoolean(false);
        AtomicBoolean taskCompleted = new AtomicBoolean(false);
        AtomicBoolean taskClosed = new AtomicBoolean(false);
        AtomicBoolean claimedOnce = new AtomicBoolean(false);
        KarateRunnerPort karate = new KarateRunnerPort() {
            @Override
            public TestRunResult run(TestRunRequest r) {
                throw new AssertionError("runQueue must use openSession");
            }

            @Override
            public Session openSession(TestRunRequest baseRequest) {
                return new Session() {
                    @Override
                    public TestRunResult runFeature(String featurePath) {
                        throw new IllegalStateException("runner crashed");
                    }

                    @Override
                    public void close() {
                        sessionClosed.set(true);
                    }
                };
            }
        };
        WorkQueue queue = () -> {
            if (!claimedOnce.compareAndSet(false, true)) {
                return Optional.empty();
            }
            return Optional.of(new WorkQueue.ClaimedTask() {
                @Override
                public String path() {
                    return "boom.feature";
                }

                @Override
                public void complete() {
                    taskCompleted.set(true);
                }

                @Override
                public void close() {
                    taskClosed.set(true);
                }
            });
        };

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new RunKarateSuite(karate, fake.launcher()).runQueue(REQUEST, List.of(app("orders")), queue));

        assertEquals("runner crashed", failure.getMessage());
        assertFalse(taskCompleted.get());
        assertTrue(taskClosed.get());
        assertTrue(sessionClosed.get());
        assertTrue(fake.log.contains("stop:orders"));
    }

    private static TestRunResult result(int failedScenarios) {
        return new TestRunResult(1, 0, 1, failedScenarios, Duration.ZERO, null, List.of(), List.of());
    }
}
