package io.vtz.apitest.domain.test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public record TestRunRequest(
        List<String> paths,
        List<String> tags,
        Path workingDir,
        Path configDir,
        Path outputDir,
        int threads,
        boolean outputHtml,
        boolean outputJsonLines,
        boolean outputCucumberJson,
        boolean outputJunitXml,
        String consoleLevel,
        Map<String, String> systemProperties,
        boolean backupReportDir,
        Boolean captureStepLogs
) {
    public TestRunRequest(
            List<String> paths,
            List<String> tags,
            Path workingDir,
            Path configDir,
            Path outputDir,
            int threads,
            boolean outputHtml,
            boolean outputJsonLines,
            boolean outputCucumberJson,
            boolean outputJunitXml,
            String consoleLevel,
            Map<String, String> systemProperties) {
        this(paths, tags, workingDir, configDir, outputDir, threads, outputHtml, outputJsonLines,
                outputCucumberJson, outputJunitXml, consoleLevel, systemProperties, false, null);
    }

    public TestRunRequest {
        paths = List.copyOf(paths == null || paths.isEmpty() ? List.of(".") : paths);
        tags = List.copyOf(tags == null ? List.of() : tags);
        systemProperties = Map.copyOf(systemProperties == null ? Map.of() : systemProperties);
        threads = Math.max(1, threads);
    }

    public TestRunRequest withPaths(List<String> newPaths) {
        return new TestRunRequest(newPaths, tags, workingDir, configDir, outputDir, threads, outputHtml, outputJsonLines,
                outputCucumberJson, outputJunitXml, consoleLevel, systemProperties, backupReportDir, captureStepLogs);
    }

    public boolean effectiveCaptureStepLogs() {
        return captureStepLogs != null
                ? captureStepLogs
                : outputHtml || outputCucumberJson || outputJunitXml;
    }
}
