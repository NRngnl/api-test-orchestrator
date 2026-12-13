package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.application.port.ApiProcessPort;
import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.application.port.ShutdownPort;
import io.vtz.apitest.application.port.WorkerDatabasePort;
import io.vtz.apitest.application.service.AppEnvironment;
import io.vtz.apitest.application.service.AppLauncher;
import io.vtz.apitest.application.service.AppStartException;
import io.vtz.apitest.application.service.DotenvParser;
import io.vtz.apitest.application.service.ParallelFalseTagScanner;
import io.vtz.apitest.application.service.WorkQueue;
import io.vtz.apitest.application.service.WorkerDatabases;
import io.vtz.apitest.application.usecase.RunKarateSuite;
import io.vtz.apitest.application.usecase.SuiteOutcome;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.shard.ShardSpec;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import io.vtz.apitest.infrastructure.config.FrameworkConfigLoader;
import io.vtz.apitest.infrastructure.db.MysqlWorkerDatabases;
import io.vtz.apitest.infrastructure.karate.FeatureFileLocator;
import io.vtz.apitest.infrastructure.karate.FileWorkQueue;
import io.vtz.apitest.infrastructure.karate.KarateCoreRunner;
import io.vtz.apitest.infrastructure.process.ApiProcessSupervisor;
import io.vtz.apitest.infrastructure.process.HealthProbe;
import io.vtz.apitest.infrastructure.process.JvmShutdown;
import io.vtz.apitest.interfaces.facade.ApiTestOrchestrator;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BiFunction;
import java.util.function.Supplier;

@Command(
        name = "api-test-orchestrator",
        mixinStandardHelpOptions = true,
        version = "0.1.0",
        description = "Run API scenario tests with API monitoring, mock support, DB fixtures, and log filtering.")
public class ApiTestOrchestratorCli implements Callable<Integer> {
    static final String NETTY_EVENT_LOOP_THREADS_PROPERTY = "io.netty.eventLoopThreads";
    static final String DEFAULT_NETTY_EVENT_LOOP_THREADS = "2";

    @Option(names = {"-c", "--config"}, description = "YAML, JSON, or TOML config file")
    Path configPath;

    @Option(names = "--include", description = "Include log regex, repeatable")
    List<String> includePatterns = new ArrayList<>();

    @Option(names = "--exclude", description = "Exclude log regex, repeatable")
    List<String> excludePatterns = new ArrayList<>();

    @Option(names = "--level", description = "Minimum API log level: DEBUG, INFO, WARN, ERROR, ALL")
    String level;

    @Option(names = "--failed-only", description = "Buffer API logs and print the latest request logs on failure")
    boolean failedOnly;

    @Option(names = "--no-color", description = "Disable ANSI colors in API JSON log output")
    boolean noColor;

    @Option(names = "--no-api", description = "Do not start the configured API process or apps")
    boolean noApi;

    @Option(names = "--worker", description = "Worker number n: databases listed under 'databases' become <name>_w<n>, created from a template")
    Integer worker;

    @Option(names = "--drop-worker-databases", description = "Drop the databases of --worker and exit without running")
    boolean dropWorkerDatabases;

    @Option(names = "--threads", description = "Parallel feature threads, overrides karate.threads")
    Integer threads;

    @Option(names = "--shard", converter = ShardSpecConverter.class, description = "Run shard k of n (1-based) of the feature files, balanced by --timings")
    ShardSpec shard;

    @Option(names = "--queue-dir", description = "Shared directory for dynamic work-stealing across parallel workers")
    Path queueDir;

    @Option(names = "--timings", description = "JSON file of feature durations in seconds, used to balance --shard")
    Path timingsPath;

    @Option(names = "--write-timings", description = "After the run, merge the feature durations into this JSON file")
    Path writeTimingsPath;

    @Parameters(arity = "0..*", description = "Scenario feature paths")
    List<String> paths = new ArrayList<>();

    KarateRunnerPort karateRunner = new KarateCoreRunner();

    Supplier<ApiProcessPort> processes = ApiProcessSupervisor::new;

    BiFunction<DatabaseTarget, DatabaseTarget, WorkerDatabasePort> workerDatabasePorts = MysqlWorkerDatabases::new;

    ShutdownPort shutdown = new JvmShutdown();

    public static void main(String[] args) {
        capNettyEventLoopThreads();
        int exitCode = new CommandLine(new ApiTestOrchestratorCli()).execute(args);
        System.exit(exitCode);
    }

    static void capNettyEventLoopThreads() {
        System.getProperties().putIfAbsent(NETTY_EVENT_LOOP_THREADS_PROPERTY, DEFAULT_NETTY_EVENT_LOOP_THREADS);
    }

    @Override
    public Integer call() {
        FrameworkConfig config = loadConfig();
        applyOverrides(config);
        TestRunRequest request = config.toTestRunRequest(paths);
        if (threads != null && threads < 1) {
            System.err.println("[engine:error] --threads must be at least 1");
            return 1;
        }
        if (shard != null && queueDir != null) {
            System.err.println("[engine:error] --queue-dir cannot be combined with --shard");
            return 1;
        }
        Path workingDir = Path.of("").toAbsolutePath();
        if (shard != null) {
            List<String> selected;
            try {
                selected = SuiteSplit.select(request.paths(), shard, timingsPath, workingDir);
            } catch (IllegalArgumentException | IOException | UncheckedIOException e) {
                System.err.println("[engine:error] " + e.getMessage());
                return 1;
            }
            if (selected.isEmpty()) {
                System.out.println("[engine] shard " + shard + " has no features to run");
                return 0;
            }
            request = request.withPaths(selected);
        } else if (queueDir != null) {
            try {
                SuiteSplit.requireFilesystemPaths(request.paths(), "--queue-dir");
            } catch (IllegalArgumentException e) {
                System.err.println("[engine:error] " + e.getMessage());
                return 1;
            }
        } else if (request.threads() > 1
                && !SuiteSplit.hasClasspathPath(request.paths())
                && !SuiteSplit.hasLineSelector(request.paths())) {
            try {
                List<String> ordered = SuiteSplit.orderLongestFirst(request.paths(), timingsPath, workingDir);
                if (ordered.size() > 1) {
                    request = request.withPaths(ordered);
                }
            } catch (IllegalArgumentException | IOException | UncheckedIOException e) {
                System.err.println("[engine:error] " + e.getMessage());
                return 1;
            }
        }
        warnOnParallelFalseTags(request.paths());

        List<AppSpec> apps;
        DatabaseNames names;
        WorkerDatabases workerDatabases;
        try {
            apps = config.toAppSpecs();
            names = config.toDatabaseNames(worker);
            config.toChildDatabaseEnv(names, key -> null);
            workerDatabases = new WorkerDatabases(
                    workerDatabasePorts.apply(config.toMysqlTarget(), config.toMysqlReplicaTarget()), names,
                    config.toLogicalDatabases());
        } catch (IllegalArgumentException e) {
            System.err.println("[engine:error] " + e.getMessage());
            return 1;
        }
        try (workerDatabases) {
            return run(config, request, apps, names, workerDatabases);
        }
    }

    private Integer run(
            FrameworkConfig config, TestRunRequest request, List<AppSpec> apps, DatabaseNames names,
            WorkerDatabases workerDatabases) {
        if (worker == null) {
            System.clearProperty(ApiTestOrchestrator.WORKER_PROPERTY);
        } else {
            System.setProperty(ApiTestOrchestrator.WORKER_PROPERTY, worker.toString());
        }
        WorkQueue queue;
        try {
            if (dropWorkerDatabases) {
                workerDatabases.drop();
                return 0;
            }
            queue = queueDir == null ? null : openWorkQueue(request);
            ApiTestOrchestrator.reserveProcessMockPorts(config.karate.mockPorts);
            if (names.perWorker()) {
                if (!noApi) {
                    apps.stream().filter(app -> app.dbEnv().isEmpty()).forEach(app -> System.err.println(
                            "[engine:warn] app '" + app.name() + "' has no dbEnv, so it uses the logical databases,"
                                    + " which every worker shares"));
                }
                workerDatabases.prepare();
                System.out.println("[engine] worker " + worker + " databases: " + String.join(", ", names.workerDatabases()));
            }
        } catch (IllegalStateException | IllegalArgumentException | IOException | UncheckedIOException e) {
            System.err.println("[engine:error] " + e.getMessage());
            return 1;
        }
        ConsoleAppEvents events = new ConsoleAppEvents(
                config.toLogFilterRule(), new ApiLogFormatter(config.logging), config.logging.failedOnly);
        AppEnvironment environment = new AppEnvironment(
                new DotenvParser(), System.getenv(), names::physical, config.toReplicaToPrimary());
        RunKarateSuite suite = new RunKarateSuite(
                karateRunner, new AppLauncher(processes, new HealthProbe(), environment, events, shutdown));

        SuiteOutcome outcome;
        Runnable unregisterMocks = shutdown.register(ApiTestOrchestrator::stopProcessMockServers);
        try {
            List<AppSpec> effectiveApps = noApi ? List.of() : apps;
            outcome = queue != null
                    ? suite.runQueue(request, effectiveApps, queue)
                    : suite.run(request, effectiveApps);
        } catch (AppStartException e) {
            System.err.println("[" + e.app() + "] " + e.getMessage());
            return 1;
        } finally {
            unregisterMocks.run();
        }
        TestRunResult result = outcome.result();
        result.features().forEach(feature -> System.out.println(ProgressLineFormatter.featureLine(feature)));
        if (!outcome.passed() && config.logging.failedOnly) {
            events.printLatestRequestLogs(noApi ? List.of() : apps);
        }
        printSummary(result);
        outcome.crashes().forEach(crash -> System.out.println(
                "[engine:error] app '" + crash.app() + "' exited with code " + crash.exitCode() + " during the run"));
        boolean timingsWritten = recordTimings(result);
        return outcome.passed() && timingsWritten ? 0 : 1;
    }

    private WorkQueue openWorkQueue(TestRunRequest request) throws IOException {
        Path workingDir = Path.of("").toAbsolutePath();
        String workerId = worker == null ? null : worker.toString();
        return FileWorkQueue.open(
                queueDir,
                workerId,
                () -> SuiteSplit.orderLongestFirst(request.paths(), timingsPath, workingDir));
    }

    private boolean recordTimings(TestRunResult result) {
        if (writeTimingsPath == null) {
            return true;
        }
        try {
            SuiteSplit.writeTimings(writeTimingsPath, result.features(), Path.of("").toAbsolutePath());
            return true;
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("[engine:error] could not write timings to " + writeTimingsPath + ": " + e.getMessage());
            return false;
        }
    }

    FrameworkConfig loadConfig() {
        if (configPath == null) {
            return new FrameworkConfig();
        }
        FrameworkConfig config = new FrameworkConfigLoader().load(configPath);
        Path absolutePath = configPath.toAbsolutePath().normalize();
        config.karate.systemProperties.put(ApiTestOrchestrator.CONFIG_PROPERTY, absolutePath.toString());
        String presetPath = ApiTestOrchestrator.configPathFromEnvironment();
        if (presetPath != null && !Path.of(presetPath).toAbsolutePath().normalize().equals(absolutePath)) {
            System.err.println("[engine:warn] --config " + absolutePath + " overrides preset " + presetPath
                    + " from -D" + ApiTestOrchestrator.CONFIG_PROPERTY + " or ATO_CONFIG");
        }
        System.setProperty(ApiTestOrchestrator.CONFIG_PROPERTY, absolutePath.toString());
        return config;
    }

    static void warnOnParallelFalseTags(List<String> featurePaths) {
        List<Path> featureFiles;
        try {
            featureFiles = FeatureFileLocator.locate(featurePaths);
        } catch (IOException | UncheckedIOException e) {
            System.err.println("[engine:warn] could not list feature files to scan for @parallel=false: " + e);
            return;
        }
        for (Path file : featureFiles) {
            try {
                for (int line : ParallelFalseTagScanner.lineNumbers(Files.readString(file))) {
                    System.err.println("[engine:warn] " + file + ":" + line
                            + " @parallel=false is ignored by Karate v2, use @lock=<name> instead");
                }
            } catch (IOException e) {
                System.err.println("[engine:warn] could not scan " + file + " for @parallel=false: " + e);
            }
        }
    }

    void applyOverrides(FrameworkConfig config) {
        if (!includePatterns.isEmpty()) {
            config.logging.includePatterns = includePatterns;
        }
        if (!excludePatterns.isEmpty()) {
            config.logging.excludePatterns = excludePatterns;
        }
        if (level != null && !level.isBlank()) {
            config.logging.level = level;
        }
        if (failedOnly) {
            config.logging.failedOnly = true;
        }
        if (noColor) {
            config.logging.colors = false;
        }
        if (threads != null) {
            config.karate.threads = threads;
        }
        config.karate.outputDir = SuiteSplit.outputDir(config.karate.outputDir, shard, worker);
    }

    private static void printSummary(TestRunResult result) {
        System.out.printf(
                "[engine] features=%d failed=%d scenarios=%d failed=%d duration=%s report=%s%n",
                result.featureCount(),
                result.featureFailedCount(),
                result.scenarioCount(),
                result.scenarioFailedCount(),
                result.duration(),
                result.reportDir());
        if (!result.errors().isEmpty()) {
            result.errors().forEach(error -> System.out.println("[engine:error] " + error));
        }
    }
}
