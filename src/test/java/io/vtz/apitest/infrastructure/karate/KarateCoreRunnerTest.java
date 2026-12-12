package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KarateCoreRunnerTest {
    @TempDir
    Path directory;

    @Test
    void doesNotBackupOutputDirAndReportsFailuresWithoutStepLogCapture() throws IOException {
        Path feature = Files.writeString(directory.resolve("sample.feature"), """
                Feature: runner check

                  Scenario: passes
                    * assert 1 == 1

                  Scenario: fails
                    * assert 1 == 2
                """);
        Path reports = directory.resolve("reports");
        Files.createDirectories(reports);
        Files.writeString(reports.resolve("marker.txt"), "existing");

        TestRunRequest request = new TestRunRequest(
                List.of(feature.toString()),
                List.of(),
                directory,
                directory,
                reports,
                1,
                false,
                false,
                false,
                false,
                "warn",
                Map.of());

        KarateCoreRunner runner = new KarateCoreRunner();
        TestRunResult result = runner.run(request);

        assertFalse(request.effectiveCaptureStepLogs());
        assertFalse(result.passed());
        assertEquals(2, result.scenarioCount());
        assertEquals(1, result.scenarioFailedCount());
        assertFalse(result.errors().isEmpty());
        try (Stream<Path> siblings = Files.list(directory)) {
            List<Path> backups = siblings
                    .filter(path -> path.getFileName().toString().startsWith("reports_"))
                    .toList();
            assertEquals(List.of(), backups);
        }
        assertTrue(Files.exists(reports.resolve("marker.txt")));
    }
}
