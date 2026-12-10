package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.AppEventsPort;
import io.vtz.apitest.application.port.ShutdownPort;
import io.vtz.apitest.domain.app.AppCrash;
import io.vtz.apitest.domain.app.AppGraph;
import io.vtz.apitest.domain.app.AppSpec;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RunningApps implements AutoCloseable {
    private static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(2);

    private final List<AppSpec> startOrder;
    private final AppEventsPort events;
    private final Map<String, ManagedApp> started = new ConcurrentHashMap<>();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private volatile Runnable unregisterShutdown = () -> {
    };

    RunningApps(List<AppSpec> startOrder, AppEventsPort events) {
        this.startOrder = startOrder;
        this.events = events;
    }

    void stopOnShutdown(ShutdownPort shutdown) {
        unregisterShutdown = shutdown.register(this::stopAllNow);
    }

    void register(ManagedApp app) {
        started.put(app.spec().name(), app);
    }

    public List<AppCrash> crashes() {
        if (stopped.get()) {
            return List.of();
        }
        return startOrder.stream()
                .map(spec -> started.get(spec.name()))
                .filter(app -> app != null)
                .flatMap(app -> app.crash().stream())
                .toList();
    }

    public void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        unregisterShutdown.run();
        List<AppSpec> stopOrder = new ArrayList<>(startOrder.stream().filter(spec -> started.containsKey(spec.name())).toList());
        Collections.reverse(stopOrder);
        DependencyRunner.run(stopOrder, spec -> AppGraph.dependents(spec.name(), startOrder), spec -> stopQuietly(started.get(spec.name()), spec.stopGrace()));
    }

    private void stopAllNow() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        unregisterShutdown.run();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            started.values().forEach(app -> executor.execute(() -> stopQuietly(app, shutdownGrace(app.spec()))));
        }
    }

    private static Duration shutdownGrace(AppSpec spec) {
        return spec.stopGrace().compareTo(SHUTDOWN_GRACE) < 0 ? spec.stopGrace() : SHUTDOWN_GRACE;
    }

    @Override
    public void close() {
        stop();
    }

    private void stopQuietly(ManagedApp app, Duration grace) {
        try {
            app.stop(grace);
        } catch (RuntimeException e) {
            events.stderr(app.spec().name(), "failed to stop: " + e);
        }
    }
}
