package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.application.port.AppEventsPort;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.log.LogFilterRule;
import io.vtz.apitest.infrastructure.log.RequestLogCorrelator;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class ConsoleAppEvents implements AppEventsPort {
    private static final int MAX_CORRELATED_REQUESTS = 16;

    private final LogFilterRule filterRule;
    private final ApiLogFormatter formatter;
    private final boolean failedOnly;
    private final Map<String, RequestLogCorrelator> correlators = new ConcurrentHashMap<>();
    private final Map<String, String> stdoutPrefixes = new ConcurrentHashMap<>();
    private final Map<String, String> stderrPrefixes = new ConcurrentHashMap<>();

    ConsoleAppEvents(LogFilterRule filterRule, ApiLogFormatter formatter, boolean failedOnly) {
        this.filterRule = filterRule;
        this.formatter = formatter;
        this.failedOnly = failedOnly;
    }

    @Override
    public void starting(AppSpec app) {
        System.out.println(stdoutPrefix(app.name()) + "starting: " + String.join(" ", app.command()));
    }

    @Override
    public void ready(AppSpec app) {
        System.out.println(ProgressLineFormatter.appReady(app.name(), app.health().url().toString()));
    }

    @Override
    public void stdout(String app, LogEvent event) {
        if (failedOnly) {
            correlator(app).accept(event);
        } else if (filterRule == null || filterRule.includes(event)) {
            System.out.println(formatter.line(stdoutPrefix(app), event));
        }
    }

    @Override
    public void stderr(String app, String line) {
        if (!failedOnly) {
            System.err.println(stderrPrefix(app).concat(line == null ? "null" : line));
        }
    }

    void printLatestRequestLogs(List<AppSpec> apps) {
        for (AppSpec app : apps) {
            System.out.println(stdoutPrefix(app.name()) + "latest request logs:");
            correlator(app.name()).lastRequestLogs()
                    .forEach(event -> System.out.println(formatter.indentedApiLine(event)));
        }
    }

    private String stdoutPrefix(String app) {
        String cached = stdoutPrefixes.get(app);
        return cached != null ? cached : stdoutPrefixes.computeIfAbsent(app, name -> "[" + name + "] ");
    }

    private String stderrPrefix(String app) {
        String cached = stderrPrefixes.get(app);
        return cached != null ? cached : stderrPrefixes.computeIfAbsent(app, name -> "[" + name + ":stderr] ");
    }

    private RequestLogCorrelator correlator(String app) {
        return correlators.computeIfAbsent(app, name -> new RequestLogCorrelator(MAX_CORRELATED_REQUESTS));
    }
}
