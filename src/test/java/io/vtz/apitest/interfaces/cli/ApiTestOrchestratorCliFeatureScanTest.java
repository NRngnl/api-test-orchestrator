package io.vtz.apitest.interfaces.cli;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiTestOrchestratorCliFeatureScanTest {
    @TempDir
    Path directory;

    private PrintStream savedErr;
    private ByteArrayOutputStream err;

    @BeforeEach
    void captureErr() {
        savedErr = System.err;
        err = new ByteArrayOutputStream();
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreErr() {
        System.setErr(savedErr);
    }

    @Test
    void warnsOncePerOccurrenceWithFileLineAndLockHint() throws IOException {
        Path feature = write("suite/tagged.feature", """
                @parallel=false
                Feature: sample

                  @parallel=false
                  Scenario: first
                    * def note = '@parallel=false'
                """);
        write("suite/clean.feature", "Feature: clean\n");

        ApiTestOrchestratorCli.warnOnParallelFalseTags(List.of(directory.resolve("suite").toString()));

        List<String> warnings = err.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(2, warnings.size());
        assertTrue(warnings.get(0).contains(feature + ":1 "));
        assertTrue(warnings.get(1).contains(feature + ":4 "));
        assertTrue(warnings.stream().allMatch(line -> line.contains("@lock=<name>")));
    }

    @Test
    void reportsRelativePathsAsGiven() throws IOException {
        write("rel/tagged.feature", "@parallel=false\nFeature: sample\n");
        Path relative = Path.of("").toAbsolutePath().relativize(directory.resolve("rel/tagged.feature"));

        ApiTestOrchestratorCli.warnOnParallelFalseTags(List.of(relative.toString()));

        assertTrue(err.toString(StandardCharsets.UTF_8).contains(relative + ":1 "));
    }

    @Test
    void featureWithoutTagProducesNoOutput() throws IOException {
        write("suite/clean.feature", "Feature: clean\n");

        ApiTestOrchestratorCli.warnOnParallelFalseTags(List.of(directory.resolve("suite").toString()));

        assertEquals("", err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void unreadableFeatureWarnsWithItsPathAndLaterFilesAreStillScanned() throws IOException {
        Path invalidUtf8 = directory.resolve("suite/a-bad.feature");
        Files.createDirectories(invalidUtf8.getParent());
        Files.write(invalidUtf8, new byte[] {(byte) 0xC3, (byte) 0x28});
        Path tagged = write("suite/b-tagged.feature", "@parallel=false\nFeature: sample\n");

        ApiTestOrchestratorCli.warnOnParallelFalseTags(List.of(directory.resolve("suite").toString()));

        List<String> warnings = err.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(2, warnings.size());
        assertTrue(warnings.get(0).contains("could not scan " + invalidUtf8));
        assertTrue(warnings.get(1).contains(tagged + ":1 "));
    }

    private Path write(String relative, String content) throws IOException {
        Path file = directory.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }
}
