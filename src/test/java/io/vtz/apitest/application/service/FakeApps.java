package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.ApiProcessPort;
import io.vtz.apitest.application.port.AppEventsPort;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.app.HealthCheck;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.process.ApiProcessSpec;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

public final class FakeApps {
    private static final int STOPPED_EXIT_CODE = 143;

    public final List<String> log = Collections.synchronizedList(new ArrayList<>());
    public final List<Runnable> shutdownActions = Collections.synchronizedList(new ArrayList<>());
    public final Map<String, Duration> graces = new ConcurrentHashMap<>();
    public final Map<String, Integer> exited = new ConcurrentHashMap<>();
    public final Map<String, String> outputOnStart = new ConcurrentHashMap<>();
    public volatile Predicate<String> healthy = name -> true;
    public volatile Consumer<String> onStart = name -> {
    };
    public volatile Consumer<String> onStop = name -> {
    };

    public static AppSpec app(String name, String... dependsOn) {
        return appWithHealthTimeout(name, Duration.ofSeconds(30), dependsOn);
    }

    public static AppSpec appWithHealthTimeout(String name, Duration healthTimeout, String... dependsOn) {
        URI url = URI.create("http://test/" + name);
        return new AppSpec(name, List.of(name), null, null, Map.of(), Map.of(), Map.of(), URI.create("http://test"),
                new HealthCheck(HealthCheck.Kind.HTTP, url, healthTimeout, Duration.ofMillis(5)),
                Duration.ofSeconds(1), List.of(dependsOn));
    }

    public static AppSpec appWithStopGrace(String name, Duration stopGrace, String... dependsOn) {
        AppSpec base = app(name, dependsOn);
        return new AppSpec(name, base.command(), null, null, Map.of(), Map.of(), Map.of(), base.baseUrl(),
                base.health(), stopGrace, base.dependsOn());
    }

    public AppLauncher launcher() {
        return new AppLauncher(
                FakeProcess::new,
                check -> {
                    String name = check.url().getPath().substring(1);
                    boolean ok = healthy.test(name);
                    if (ok) {
                        log.add("healthy:" + name);
                    }
                    return ok;
                },
                new AppEnvironment(new DotenvParser(), Map.of(), UnaryOperator.identity(), true),
                new AppEventsPort() {
                    @Override
                    public void starting(AppSpec app) {
                    }

                    @Override
                    public void ready(AppSpec app) {
                        log.add("ready:" + app.name());
                    }

                    @Override
                    public void stdout(String app, LogEvent event) {
                    }

                    @Override
                    public void stderr(String app, String line) {
                        log.add("stderr:" + app + ":" + line);
                    }
                },
                action -> {
                    shutdownActions.add(action);
                    return () -> shutdownActions.remove(action);
                });
    }

    public int indexOf(String entry) {
        int index = log.indexOf(entry);
        if (index < 0) {
            throw new AssertionError(entry + " is missing from " + log);
        }
        return index;
    }

    private final class FakeProcess implements ApiProcessPort {
        private String name;
        private volatile boolean stopped;

        @Override
        public void start(ApiProcessSpec spec, Consumer<LogEvent> stdout, Consumer<String> stderr) {
            name = spec.command().getFirst();
            log.add("start:" + name);
            String output = outputOnStart.get(name);
            if (output != null) {
                stdout.accept(new LogEvent(Instant.now(), null, output, output, false, null, null, null, null, null, null, null));
            }
            onStart.accept(name);
        }

        @Override
        public boolean awaitReady(ApiProcessSpec spec) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int stop() {
            return stop(Duration.ZERO);
        }

        @Override
        public int stop(Duration grace) {
            log.add("stop:" + name);
            graces.put(name, grace);
            onStop.accept(name);
            log.add("stopped:" + name);
            stopped = true;
            return STOPPED_EXIT_CODE;
        }

        @Override
        public boolean isRunning() {
            return !stopped && !exited.containsKey(name);
        }

        @Override
        public OptionalInt exitCode() {
            if (stopped) {
                return OptionalInt.of(STOPPED_EXIT_CODE);
            }
            Integer code = exited.get(name);
            return code == null ? OptionalInt.empty() : OptionalInt.of(code);
        }

        @Override
        public void close() {
            stop();
        }
    }
}
