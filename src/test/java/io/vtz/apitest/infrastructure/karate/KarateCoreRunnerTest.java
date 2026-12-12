package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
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

    @Test
    void suppressesKarateConsoleSummaryWhenConsoleLevelIsOff() throws IOException {
        Path feature = Files.writeString(directory.resolve("quiet.feature"), """
                Feature: quiet run

                  Scenario: passes
                    * assert 2 + 2 == 4
                """);
        TestRunRequest request = new TestRunRequest(
                List.of(feature.toString()),
                List.of(),
                directory,
                directory,
                directory.resolve("quiet-reports"),
                1,
                false,
                false,
                false,
                false,
                "off",
                Map.of());

        PrintStream previousOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            TestRunResult result = new KarateCoreRunner().run(request);
            assertTrue(result.passed());
            assertEquals(1, result.scenarioCount());
        } finally {
            System.setOut(previousOut);
        }
        assertFalse(captured.toString(StandardCharsets.UTF_8).contains("Karate 2."));
    }
}
