package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.domain.shard.FeatureKey;
import io.vtz.apitest.domain.shard.ShardSpec;
import io.vtz.apitest.domain.test.FeatureRunResult;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import io.vtz.apitest.infrastructure.karate.TimingsFile;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiTestOrchestratorCliSplitTest extends CliWorkerFixture {
    private static final String CONFIG = "karate:\n  threads: 2\n  outputDir: out/reports\n";

    private final List<TestRunRequest> requests = new CopyOnWriteArrayList<>();

    @Test
    void threadsFlagOverridesTheConfiguredThreads() throws IOException {
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.threads = 5;
        cli.karateRunner = recordingRunner(List.of());

        assertEquals(0, cli.call());
        assertEquals(5, requests.getFirst().threads());
    }

    @Test
    void configuredThreadsApplyWithoutTheFlag() throws IOException {
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.karateRunner = recordingRunner(List.of());

        assertEquals(0, cli.call());
        assertEquals(2, requests.getFirst().threads());
    }

    @Test
    void threadsBelowOneAreRejectedBeforeAnythingRuns() throws IOException {
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.threads = 0;
        cli.karateRunner = recordingRunner(List.of());

        assertEquals(1, cli.call());
        assertEquals(List.of(), requests);
        assertTrue(err().contains("--threads must be at least 1"), err());
    }

    @Test
    void shardRunsOnlyItsFeaturesAndWritesToItsOwnOutputDirectory() throws IOException {
        feature("a-long.feature");
        feature("b.feature");
        feature("c.feature");
        Path timings = Files.writeString(directory.resolve("timings.json"),
                "{\"%s\": 90.0, \"%s\": 1.0, \"%s\": 1.0}".formatted(key("a-long.feature"), key("b.feature"), key("c.feature")));
        ApiTestOrchestratorCli first = shardCli(new ShardSpec(1, 2), timings);
        ApiTestOrchestratorCli second = shardCli(new ShardSpec(2, 2), timings);

        assertEquals(0, first.call());
        assertEquals(0, second.call());

        assertEquals(List.of(key("a-long.feature")), requests.get(0).paths());
        assertEquals(List.of(key("b.feature"), key("c.feature")), requests.get(1).paths());
        assertEquals(Path.of("out/reports/shard-1-of-2"), requests.get(0).outputDir());
        assertEquals(Path.of("out/reports/shard-2-of-2"), requests.get(1).outputDir());
    }

    @Test
    void shardWithoutFeaturesExitsZeroWithAClearLineAndRunsNothing() throws IOException {
        feature("only.feature");
        ApiTestOrchestratorCli cli = shardCli(new ShardSpec(2, 2), null);

        assertEquals(0, cli.call());
        assertEquals(List.of(), requests);
        assertTrue(out().contains("[engine] shard 2/2 has no features to run"), out());
    }

    @Test
    void shardRefusesClasspathPaths() throws IOException {
        ApiTestOrchestratorCli cli = shardCli(new ShardSpec(1, 2), null);
        cli.paths = List.of("classpath:features");

        assertEquals(1, cli.call());
        assertEquals(List.of(), requests);
        assertTrue(err().contains("--shard needs feature files on disk"), err());
    }

    @Test
    void workerGetsItsOwnOutputDirectory() throws IOException {
        ApiTestOrchestratorCli cli = cli(CONFIG + DATABASES, 3);
        cli.karateRunner = recordingRunner(List.of());

        assertEquals(0, cli.call());
        assertEquals(Path.of("out/reports/worker-3"), requests.getFirst().outputDir());
    }

    @Test
    void outputDirectoryIsUnchangedWithoutShardOrWorker() throws IOException {
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.karateRunner = recordingRunner(List.of());

        assertEquals(0, cli.call());
        assertEquals(Path.of("out/reports"), requests.getFirst().outputDir());
    }

    @Test
    void outputDirectoryNamesShardAndWorkerTogether() {
        assertEquals("out/shard-2-of-4-worker-3", SuiteSplit.outputDir("out", new ShardSpec(2, 4), 3));
        assertEquals("target/karate-reports/shard-1-of-2", SuiteSplit.outputDir(null, new ShardSpec(1, 2), null));
    }

    @Test
    void writeTimingsMergesTheFeatureDurationsOfTheRun() throws IOException {
        Path file = Files.writeString(directory.resolve("timings.json"), "{\"old.feature\": 4.0, \"%s\": 9.0}".formatted(key("a.feature")));
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.writeTimingsPath = file;
        cli.karateRunner = recordingRunner(List.of(new FeatureRunResult(
                "a.feature", 1, 1, 0, Duration.ofMillis(2500), directory.resolve("a.feature"))));

        assertEquals(0, cli.call());

        String expected = "{\n  \"%s\" : 2.5,\n  \"old.feature\" : 4.0\n}\n".formatted(key("a.feature"));
        assertEquals(expected, Files.readString(file));
    }

    @Test
    void failedTimingsWriteFailsTheRunWithAnEngineError() throws IOException {
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.writeTimingsPath = Files.writeString(directory.resolve("bad.json"), "not json");
        cli.karateRunner = recordingRunner(List.of());

        assertEquals(1, cli.call());
        assertTrue(err().contains("[engine:error] could not write timings"), err());
    }

    @Test
    void malformedShardIsAUsageError() {
        StringWriter usage = new StringWriter();
        CommandLine command = new CommandLine(new ApiTestOrchestratorCli());
        command.setErr(new PrintWriter(usage));

        assertEquals(2, command.execute("--shard", "5/4"));
        assertTrue(usage.toString().contains("invalid shard 5/4"), usage.toString());
        assertEquals(2, command.execute("--shard", "junk"));
        assertEquals(2, command.execute("--shard", "2/0"));
    }

    @Test
    void shutdownActionsAreUnregisteredAfterANormalRun() throws IOException {
        List<Runnable> registered = new ArrayList<>();
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.karateRunner = recordingRunner(List.of());
        cli.shutdown = action -> {
            registered.add(action);
            return () -> registered.remove(action);
        };

        assertEquals(0, cli.call());
        assertEquals(List.of(), registered);
    }

    @Test
    void threadsGreaterThanOneOrdersFilesystemFeaturesLongestFirst() throws IOException {
        feature("a-fast.feature");
        feature("b-slow.feature");
        feature("c-medium.feature");
        Path timings = Files.writeString(directory.resolve("timings.json"),
                "{\"%s\": 1.0, \"%s\": 30.0, \"%s\": 10.0}"
                        .formatted(key("a-fast.feature"), key("b-slow.feature"), key("c-medium.feature")));
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.timingsPath = timings;
        cli.karateRunner = recordingRunner(List.of());

        assertEquals(0, cli.call());
        assertEquals(
                List.of(key("b-slow.feature"), key("c-medium.feature"), key("a-fast.feature")),
                requests.getFirst().paths());
    }

    @Test
    void threadsEqualToOneAndClasspathPathsAreNotReordered() throws IOException {
        feature("a-fast.feature");
        feature("b-slow.feature");
        Path timings = Files.writeString(directory.resolve("timings.json"),
                "{\"%s\": 1.0, \"%s\": 30.0}".formatted(key("a-fast.feature"), key("b-slow.feature")));

        ApiTestOrchestratorCli singleThread = cli("karate:\n  threads: 1\n  outputDir: out/reports\n", null);
        singleThread.timingsPath = timings;
        singleThread.karateRunner = recordingRunner(List.of());
        assertEquals(0, singleThread.call());
        assertEquals(List.of(directory.toString()), requests.getFirst().paths());

        ApiTestOrchestratorCli classpathCli = cli(CONFIG, null);
        classpathCli.paths = List.of("classpath:features");
        classpathCli.karateRunner = recordingRunner(List.of());
        assertEquals(0, classpathCli.call());
        assertEquals(List.of("classpath:features"), requests.get(1).paths());
    }

    @Test
    void queueDirRejectsCombiningWithShard() throws IOException {
        ApiTestOrchestratorCli cli = shardCli(new ShardSpec(1, 2), null);
        cli.queueDir = directory.resolve("queue");

        assertEquals(1, cli.call());
        assertEquals(List.of(), requests);
        assertTrue(err().contains("[engine:error] --queue-dir cannot be combined with --shard"), err());
    }

    @Test
    void queueDirRefusesClasspathPaths() throws IOException {
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.queueDir = directory.resolve("queue");
        cli.paths = List.of("classpath:features");
        cli.karateRunner = recordingRunner(List.of());

        assertEquals(1, cli.call());
        assertEquals(List.of(), requests);
        assertTrue(err().contains("--queue-dir needs feature files on disk"), err());
    }

    @Test
    void queueDirRunsFeaturesLongestFirstViaSharedSessionAndParsesCliOption() throws IOException {
        feature("a-fast.feature");
        feature("b-slow.feature");
        feature("c-medium.feature");
        Path timings = Files.writeString(directory.resolve("timings.json"),
                "{\"%s\": 1.0, \"%s\": 40.0, \"%s\": 15.0}"
                        .formatted(key("a-fast.feature"), key("b-slow.feature"), key("c-medium.feature")));
        Path queueDir = directory.resolve("queue");
        Path writtenTimings = directory.resolve("written-timings.json");
        Path configFile = Files.writeString(directory.resolve("ato.yml"),
                "karate:\n  threads: 1\n  outputDir: out/reports\n");

        List<String> executed = new CopyOnWriteArrayList<>();
        AtomicInteger sessionsOpened = new AtomicInteger();
        AtomicInteger sessionsClosed = new AtomicInteger();
        ApiTestOrchestratorCli cli = new ApiTestOrchestratorCli();
        cli.karateRunner = sessionRunner(executed, sessionsOpened, sessionsClosed);

        int exitCode = new CommandLine(cli).execute(
                "--config", configFile.toString(),
                "--no-color",
                "--worker", "1",
                "--timings", timings.toString(),
                "--write-timings", writtenTimings.toString(),
                "--queue-dir", queueDir.toString(),
                directory.toString());

        assertEquals(0, exitCode, err());
        assertEquals(1, sessionsOpened.get());
        assertEquals(1, sessionsClosed.get());
        assertEquals(
                List.of(key("b-slow.feature"), key("c-medium.feature"), key("a-fast.feature")),
                executed);
        assertEquals(3, TimingsFile.read(writtenTimings).seconds().size());

        ApiTestOrchestratorCli secondWorker = cli("karate:\n  threads: 1\n  outputDir: out/reports\n", 2);
        secondWorker.queueDir = queueDir;
        secondWorker.karateRunner = sessionRunner(executed, sessionsOpened, sessionsClosed);
        assertEquals(0, secondWorker.call());
        assertEquals(3, executed.size());
    }

    @Test
    void queueDirDistributesFeaturesAcrossParallelCliWorkersAndMergesTimingsSafely() throws Exception {
        for (int i = 1; i <= 8; i++) {
            feature(String.format("f-%02d.feature", i));
        }
        Path queueDir = directory.resolve("parallel-queue");
        Path writtenTimings = directory.resolve("merged-timings.json");
        List<String> executed = new CopyOnWriteArrayList<>();
        AtomicInteger sessionsOpened = new AtomicInteger();
        AtomicInteger sessionsClosed = new AtomicInteger();

        ApiTestOrchestratorCli worker1Cli = cli("karate:\n  threads: 1\n  outputDir: out/reports\n", 1);
        worker1Cli.queueDir = queueDir;
        worker1Cli.writeTimingsPath = writtenTimings;
        worker1Cli.karateRunner = sessionRunner(executed, sessionsOpened, sessionsClosed);

        ApiTestOrchestratorCli worker2Cli = cli("karate:\n  threads: 1\n  outputDir: out/reports\n", 2);
        worker2Cli.queueDir = queueDir;
        worker2Cli.writeTimingsPath = writtenTimings;
        worker2Cli.karateRunner = sessionRunner(executed, sessionsOpened, sessionsClosed);

        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<Integer> worker1 = executor.submit(() -> {
                start.await();
                return worker1Cli.call();
            });
            Future<Integer> worker2 = executor.submit(() -> {
                start.await();
                return worker2Cli.call();
            });
            start.countDown();
            assertEquals(0, worker1.get(15, TimeUnit.SECONDS));
            assertEquals(0, worker2.get(15, TimeUnit.SECONDS));
        }

        assertEquals(8, executed.size());
        assertEquals(8, Set.copyOf(executed).size());
        assertEquals(2, sessionsOpened.get());
        assertEquals(2, sessionsClosed.get());
        assertEquals(8, TimingsFile.read(writtenTimings).seconds().size());
    }

    private KarateRunnerPort sessionRunner(
            List<String> executed, AtomicInteger sessionsOpened, AtomicInteger sessionsClosed) {
        return new KarateRunnerPort() {
            @Override
            public TestRunResult run(TestRunRequest request) {
                throw new AssertionError("queue mode must use openSession");
            }

            @Override
            public Session openSession(TestRunRequest baseRequest) {
                sessionsOpened.incrementAndGet();
                return new Session() {
                    @Override
                    public TestRunResult runFeature(String featurePath) {
                        executed.add(featurePath);
                        FeatureRunResult feature = new FeatureRunResult(
                                featurePath, 1, 1, 0, Duration.ofMillis(500), Path.of(featurePath));
                        return new TestRunResult(
                                1, 0, 1, 0, Duration.ofMillis(500), baseRequest.outputDir(), List.of(), List.of(feature));
                    }

                    @Override
                    public void close() {
                        sessionsClosed.incrementAndGet();
                    }
                };
            }
        };
    }

    private ApiTestOrchestratorCli shardCli(ShardSpec shard, Path timings) throws IOException {
        ApiTestOrchestratorCli cli = cli(CONFIG, null);
        cli.shard = shard;
        cli.timingsPath = timings;
        cli.karateRunner = recordingRunner(List.of());
        return cli;
    }

    private Path feature(String name) throws IOException {
        return Files.writeString(directory.resolve(name), "Feature: sample\n");
    }

    private String key(String name) {
        return FeatureKey.of(directory.resolve(name), Path.of("").toAbsolutePath());
    }

    private KarateRunnerPort recordingRunner(List<FeatureRunResult> features) {
        return request -> {
            requests.add(request);
            return new TestRunResult(1, 0, 1, 0, Duration.ZERO, null, List.of(), features);
        };
    }
}
