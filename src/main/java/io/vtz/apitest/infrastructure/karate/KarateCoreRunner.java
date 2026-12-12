package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.domain.test.FeatureRunResult;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import io.karatelabs.core.FeatureResult;
import io.karatelabs.core.Runner;
import io.karatelabs.core.SuiteResult;
import io.karatelabs.http.HttpClientFactory;
import io.karatelabs.output.LogLevel;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

public class KarateCoreRunner implements KarateRunnerPort {
    @Override
    public TestRunResult run(TestRunRequest request) {
        try (PooledHttpClientFactory httpClientFactory = new PooledHttpClientFactory(request.threads())) {
            Runner.Builder builder = configureBuilder(request, httpClientFactory);
            SuiteResult result = builder.parallel(request.threads());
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
    }

    static Runner.Builder configureBuilder(TestRunRequest request, HttpClientFactory httpClientFactory) {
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
                .httpClientFactory(httpClientFactory);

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
}
