package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.ApiProcessPort;
import io.vtz.apitest.application.port.AppEventsPort;
import io.vtz.apitest.application.port.HealthProbePort;
import io.vtz.apitest.application.port.ShutdownPort;
import io.vtz.apitest.domain.app.AppGraph;
import io.vtz.apitest.domain.app.AppSpec;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

public final class AppLauncher {
    private final Supplier<ApiProcessPort> processes;
    private final HealthProbePort probe;
    private final AppEnvironment environment;
    private final AppEventsPort events;
    private final ShutdownPort shutdown;

    public AppLauncher(
            Supplier<ApiProcessPort> processes,
            HealthProbePort probe,
            AppEnvironment environment,
            AppEventsPort events,
            ShutdownPort shutdown) {
        this.processes = processes;
        this.probe = probe;
        this.environment = environment;
        this.events = events;
        this.shutdown = shutdown;
    }

    public RunningApps start(List<AppSpec> specs) {
        List<AppSpec> order = AppGraph.startOrder(specs);
        RunningApps running = new RunningApps(order, events);
        running.stopOnShutdown(shutdown);
        AtomicBoolean aborted = new AtomicBoolean();
        try {
            DependencyRunner.run(order, AppSpec::dependsOn, spec -> {
                if (!aborted.get()) {
                    launch(spec, running, aborted);
                }
            });
        } catch (CompletionException e) {
            running.stop();
            throw e.getCause() instanceof AppStartException failure ? failure : e;
        }
        return running;
    }

    private void launch(AppSpec spec, RunningApps running, AtomicBoolean aborted) {
        ManagedApp app = new ManagedApp(spec, processes.get());
        try {
            app.start(environment, events);
            running.register(app);
            if (app.awaitHealthy(probe, aborted::get)) {
                events.ready(spec);
            }
        } catch (RuntimeException e) {
            aborted.set(true);
            throw e;
        }
    }
}
