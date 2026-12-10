package io.vtz.apitest.domain.test;

import java.nio.file.Path;
import java.time.Duration;

public record FeatureRunResult(
        String name,
        int scenarioCount,
        int scenarioPassedCount,
        int scenarioFailedCount,
        Duration duration,
        Path path
) {
    public boolean passed() {
        return scenarioFailedCount == 0;
    }
}
