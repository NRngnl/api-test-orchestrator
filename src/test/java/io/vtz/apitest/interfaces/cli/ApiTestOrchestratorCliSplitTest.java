package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.domain.shard.FeatureKey;
import io.vtz.apitest.domain.shard.ShardSpec;
import io.vtz.apitest.domain.test.FeatureRunResult;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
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
import java.util.concurrent.CopyOnWriteArrayList;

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
