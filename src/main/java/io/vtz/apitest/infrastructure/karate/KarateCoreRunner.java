package io.vtz.apitest.infrastructure.karate;

import io.karatelabs.common.Resource;
import io.karatelabs.core.FeatureResult;
import io.karatelabs.core.FeatureRunEvent;
import io.karatelabs.core.RunEventType;
import io.karatelabs.core.RunListener;
import io.karatelabs.core.Runner;
import io.karatelabs.core.SuiteResult;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.http.HttpClientFactory;
import io.karatelabs.output.LogLevel;
import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.domain.test.FeatureRunResult;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

public class KarateCoreRunner implements KarateRunnerPort {
    @Override
    public TestRunResult run(TestRunRequest request) {
        try (PooledHttpClientFactory httpClientFactory = new PooledHttpClientFactory(request.threads())) {
            Runner.Builder builder = configureBuilder(request, httpClientFactory);
            return toTestRunResult(builder.parallel(request.threads()));
        }
    }

    @Override
    public Session openSession(TestRunRequest baseRequest) {
        return new PooledSession(baseRequest);
    }

    static Runner.Builder configureBuilder(TestRunRequest request, HttpClientFactory httpClientFactory) {
        return configureBuilder(
                request,
                httpClientFactory,
                new ConcurrentHashMap<>(),
                new ConcurrentHashMap<>(),
                new ConcurrentHashMap<>());
    }

    static Runner.Builder configureBuilder(
            TestRunRequest request,
            HttpClientFactory httpClientFactory,
            Map<String, Map<String, Object>> callOnceCacheStore,
            Map<String, ReentrantLock> callOnceLockStore,
            Map<String, Map<String, Object>> setupOnceCacheStore) {
        Runner.Builder builder = Runner.builder()
                .path(request.paths())
                .outputHtmlReport(request.outputHtml())
                .outputJsonLines(request.outputJsonLines())
                .outputCucumberJson(request.outputCucumberJson())
                .outputJunitXml(request.outputJunitXml())
                .backupOutputDir(request.backupReportDir())
                .captureStepLogs(request.effectiveCaptureStepLogs())
                .retainCallResults(false)
                .retainStepLogs(false)
                .logLevel(toKarateLogLevel(request.consoleLevel()))
                .outputConsoleSummary(shouldOutputConsoleSummary(request.consoleLevel()))
                .httpClientFactory(httpClientFactory)
                .callOnceCacheStore(callOnceCacheStore, callOnceLockStore)
                .setupOnceCacheStore(setupOnceCacheStore)
                .listener(evictingListener(callOnceCacheStore, callOnceLockStore, setupOnceCacheStore));

        if (!request.tags().isEmpty()) {
            builder.tags(request.tags().toArray(String[]::new));
        }
        if (request.workingDir() != null) {
            builder.workingDir(request.workingDir());
        }
        if (request.configDir() != null) {
            builder.configDir(request.configDir().toString());
        }
        if (request.outputDir() != null) {
            builder.outputDir(request.outputDir());
        }
        if (request.consoleLevel() != null && !request.consoleLevel().isBlank()) {
            builder.consoleLevel(request.consoleLevel());
        }
        request.systemProperties().forEach(builder::systemProperty);
        return builder;
    }

    static boolean shouldOutputConsoleSummary(String consoleLevel) {
        if (consoleLevel == null || consoleLevel.isBlank()) {
            return true;
        }
        String normalized = consoleLevel.trim().toUpperCase(Locale.ROOT);
        return !normalized.equals("OFF") && !normalized.equals("NONE");
    }

    static LogLevel toKarateLogLevel(String consoleLevel) {
        if (consoleLevel == null || consoleLevel.isBlank()) {
            return LogLevel.INFO;
        }
        return switch (consoleLevel.trim().toUpperCase(Locale.ROOT)) {
            case "TRACE" -> LogLevel.TRACE;
            case "DEBUG" -> LogLevel.DEBUG;
            case "WARN" -> LogLevel.WARN;
            case "ERROR", "OFF", "NONE" -> LogLevel.ERROR;
            default -> LogLevel.INFO;
        };
    }

    private static RunListener evictingListener(
            Map<String, Map<String, Object>> callOnceCacheStore,
            Map<String, ReentrantLock> callOnceLockStore,
            Map<String, Map<String, Object>> setupOnceCacheStore) {
        return event -> {
            if (event.getType() == RunEventType.FEATURE_EXIT
                    && event instanceof FeatureRunEvent featureEvent
                    && featureEvent.source() != null
                    && featureEvent.source().getCallDepth() == 0) {
                String key = featureKey(featureEvent.source().getFeature());
                if (key != null) {
                    callOnceCacheStore.remove(key);
                    callOnceLockStore.remove(key);
                    setupOnceCacheStore.remove(key);
                }
            }
            return true;
        };
    }

    private static String featureKey(Feature feature) {
        if (feature == null) {
            return null;
        }
        Resource resource = feature.getResource();
        if (resource == null) {
            return null;
        }
        URI uri = resource.getUri();
        return uri != null ? uri.toString() : resource.getPrefixedPath();
    }

    private static TestRunResult toTestRunResult(SuiteResult result) {
        Path reportDir = result.getReportDir();
        return new TestRunResult(
                result.getFeatureCount(),
                result.getFeatureFailedCount(),
                result.getScenarioCount(),
                result.getScenarioFailedCount(),
                Duration.ofMillis(result.getDurationMillis()),
                reportDir,
                result.getErrors(),
                featureResults(result));
    }

    private static List<FeatureRunResult> featureResults(SuiteResult result) {
        return result.getFeatureResults().stream()
                .map(KarateCoreRunner::featureResult)
                .toList();
    }

    private static FeatureRunResult featureResult(FeatureResult result) {
        return new FeatureRunResult(
                result.getDisplayName(),
                result.getScenarioCount(),
                result.getPassedCount(),
                result.getFailedCount(),
                Duration.ofMillis(result.getDurationMillis()),
                result.getFeature().getResource().getPath());
    }

    private static final class PooledSession implements Session {
        private final TestRunRequest baseRequest;
        private final PooledHttpClientFactory httpClientFactory;
        private final Map<String, Object> callSingleCache = new ConcurrentHashMap<>();
        private final ReentrantLock callSingleLock = new ReentrantLock();

        private PooledSession(TestRunRequest baseRequest) {
            this.baseRequest = baseRequest;
            this.httpClientFactory = new PooledHttpClientFactory(baseRequest.threads());
        }

        @Override
        public TestRunResult runFeature(String featurePath) {
            TestRunRequest featureRequest = baseRequest.withPaths(List.of(featurePath));
            Runner.Builder builder = configureBuilder(featureRequest, httpClientFactory)
                    .callSingleCache(callSingleCache, callSingleLock);
            return toTestRunResult(builder.parallel(featureRequest.threads()));
        }

        @Override
        public void close() {
            callSingleCache.clear();
            httpClientFactory.close();
        }
    }
}
