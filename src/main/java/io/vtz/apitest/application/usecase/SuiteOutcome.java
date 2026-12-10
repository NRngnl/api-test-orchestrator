package io.vtz.apitest.application.usecase;

import io.vtz.apitest.domain.app.AppCrash;
import io.vtz.apitest.domain.test.TestRunResult;

import java.util.List;

public record SuiteOutcome(TestRunResult result, List<AppCrash> crashes) {
    public SuiteOutcome {
        crashes = List.copyOf(crashes);
    }

    public boolean passed() {
        return result.passed() && crashes.isEmpty();
    }
}
