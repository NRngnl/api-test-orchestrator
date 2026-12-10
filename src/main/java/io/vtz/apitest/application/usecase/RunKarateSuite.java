package io.vtz.apitest.application.usecase;

import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.application.service.AppLauncher;
import io.vtz.apitest.application.service.RunningApps;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.test.TestRunRequest;

import java.util.List;

public class RunKarateSuite {
    private final KarateRunnerPort karateRunner;
    private final AppLauncher launcher;

    public RunKarateSuite(KarateRunnerPort karateRunner, AppLauncher launcher) {
        this.karateRunner = karateRunner;
        this.launcher = launcher;
    }

    public SuiteOutcome run(TestRunRequest request, List<AppSpec> apps) {
        if (apps.isEmpty()) {
            return new SuiteOutcome(karateRunner.run(request), List.of());
        }
        try (RunningApps running = launcher.start(apps)) {
            return new SuiteOutcome(karateRunner.run(request), running.crashes());
        }
    }
}
