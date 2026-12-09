package io.vtz.apitest.domain.shard;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FeatureKeyTest {
    private static final Path ROOT = Path.of("/work/project");

    @Test
    void relativePathsAreNormalizedAgainstTheWorkingDirectory() {
        assertEquals("features/a.feature", FeatureKey.of(Path.of("./features/sub/../a.feature"), ROOT));
    }

    @Test
    void absolutePathsInsideTheWorkingDirectoryBecomeRelative() {
        assertEquals("features/a.feature", FeatureKey.of(Path.of("/work/project/features/a.feature"), ROOT));
    }

    @Test
    void sameFeatureOnTwoCheckoutsGetsTheSameKey() {
        Path otherRoot = Path.of("/builds/42/project");

        assertEquals(
                FeatureKey.of(Path.of("/work/project/features/a.feature"), ROOT),
                FeatureKey.of(Path.of("/builds/42/project/features/a.feature"), otherRoot));
    }

    @Test
    void pathsOutsideTheWorkingDirectoryStayAbsolute() {
        assertEquals("/elsewhere/a.feature", FeatureKey.of(Path.of("/elsewhere/a.feature"), ROOT));
        assertEquals("/work/other/a.feature", FeatureKey.of(Path.of("../other/a.feature"), ROOT));
    }
}
