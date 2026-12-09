package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.AppEventsPort;
import io.vtz.apitest.domain.app.AppCrash;
import io.vtz.apitest.domain.app.AppGraph;
import io.vtz.apitest.domain.app.AppSpec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RunningApps implements AutoCloseable {
    private final List<AppSpec> startOrder;
    private final AppEventsPort events;
    private final Map<String, ManagedApp> started = new ConcurrentHashMap<>();
    private final AtomicBoolean stopped = new AtomicBoolean();

    RunningApps(List<AppSpec> startOrder, AppEventsPort events) {
        this.startOrder = startOrder;
        this.events = events;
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
        List<AppSpec> stopOrder = new ArrayList<>(startOrder.stream().filter(spec -> started.containsKey(spec.name())).toList());
        Collections.reverse(stopOrder);
        DependencyRunner.run(stopOrder, spec -> AppGraph.dependents(spec.name(), startOrder), this::stopQuietly);
    }

    @Override
    public void close() {
        stop();
    }

    private void stopQuietly(AppSpec spec) {
        try {
            started.get(spec.name()).stop();
        } catch (RuntimeException e) {
            events.stderr(spec.name(), "failed to stop: " + e);
        }
    }
}
