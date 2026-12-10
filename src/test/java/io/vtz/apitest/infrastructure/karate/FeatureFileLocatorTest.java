package io.vtz.apitest.infrastructure.karate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeatureFileLocatorTest {
    @TempDir
    Path root;

    @Test
    void walksDirectoriesRecursivelyForFeatureFilesOnly() throws IOException {
        Path first = touch("suite/a.feature");
        Path nested = touch("suite/nested/deep/b.feature");
        touch("suite/notes.txt");
        touch("suite/nested/helper.js");

        List<Path> found = FeatureFileLocator.locate(List.of(root.resolve("suite").toString()));

        assertEquals(List.of(first, nested), found);
    }

    @Test
    void acceptsFeatureFilesWithLineSelectorsAndSkipsMissingOrForeignPaths() throws IOException {
        Path selected = touch("one.feature");
        touch("readme.md");

        List<Path> found = FeatureFileLocator.locate(
                List.of(selected + ":12", root.resolve("readme.md").toString(), root.resolve("absent.feature").toString(), "classpath:mocks/x.feature"));

        assertEquals(List.of(selected), found);
    }

    @Test
    void keepsRelativePathsRelativeToTheJvmWorkingDirectory() throws IOException {
        Path feature = touch("suite/a.feature");
        Path relativeDirectory = Path.of("").toAbsolutePath().relativize(root.resolve("suite"));

        List<Path> found = FeatureFileLocator.locate(List.of(relativeDirectory.toString()));

        assertEquals(List.of(relativeDirectory.resolve("a.feature")), found);
        assertTrue(Files.isSameFile(feature, found.getFirst()));
    }

    @Test
    void listsAFileOnceWhenSeveralPathsReachIt() throws IOException {
        Path feature = touch("suite/a.feature");

        List<Path> found = FeatureFileLocator.locate(List.of(root.resolve("suite").toString(), feature.toString(), feature + ":3"));

        assertEquals(List.of(feature), found);
    }

    private Path touch(String relative) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "Feature: sample\n");
    }
}
