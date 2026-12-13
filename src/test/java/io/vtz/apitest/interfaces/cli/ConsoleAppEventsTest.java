package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.application.service.FakeApps;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.log.LogFilterRule;
import io.vtz.apitest.domain.log.LogLevel;
import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsoleAppEventsTest {
    private PrintStream savedOut;
    private ByteArrayOutputStream out;

    @BeforeEach
    void captureOut() {
        savedOut = System.out;
        out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreOut() {
        System.setOut(savedOut);
    }

    @Test
    void streamsLiveWithoutRetainingCorrelatedLogsWhenFailedOnlyIsFalse() {
        ConsoleAppEvents events = events(false);

        events.stdout("api", event("req-1", "REQUEST", "/orders"));
        String live = out.toString(StandardCharsets.UTF_8);
        out.reset();
        events.printLatestRequestLogs(List.of(FakeApps.app("api")));

        assertTrue(live.contains("[api] REQUEST"));
        assertEquals("[api] latest request logs:\n", out.toString(StandardCharsets.UTF_8));
    }

    @Test
    void buffersAndPrintsLatestRequestLogsWhenFailedOnlyIsTrue() {
        ConsoleAppEvents events = events(true);

        events.stdout("api", event("req-1", "REQUEST", "/orders"));
        events.stdout("api", event("req-2", "REQUEST", "/billing"));
        assertEquals("", out.toString(StandardCharsets.UTF_8));

        events.printLatestRequestLogs(List.of(FakeApps.app("api")));
        String dumped = out.toString(StandardCharsets.UTF_8);

        assertFalse(dumped.contains("/orders"));
        assertTrue(dumped.contains("  REQUEST /billing"));
    }

    @Test
    void boundsBufferedLatestRequestLogsAcrossManyRequestsAndHighVolumeRequest() {
        ConsoleAppEvents events = events(true);

        for (int i = 0; i < 20; i++) {
            events.stdout("api", event("req-" + i, "REQUEST", "/batch/" + i));
        }
        for (int i = 0; i < 300; i++) {
            events.stdout("api", event("req-final", "step-" + i, "/final"));
        }

        events.printLatestRequestLogs(List.of(FakeApps.app("api")));
        List<String> lines = out.toString(StandardCharsets.UTF_8).lines().toList();

        assertEquals(257, lines.size());
        assertEquals("[api] latest request logs:", lines.getFirst());
        assertFalse(lines.stream().anyMatch(line -> line.contains("/batch/")));
        assertFalse(lines.stream().anyMatch(line -> line.contains("step-0 ")));
        assertTrue(lines.get(1).contains("step-44 "));
        assertTrue(lines.getLast().contains("step-299 "));
    }

    @Test
    void skipsFormattingForRejectedEventsWhenFailedOnlyIsFalse() {
        FrameworkConfig.Logging logging = new FrameworkConfig.Logging();
        logging.colors = false;
        ConsoleAppEvents events = new ConsoleAppEvents(
                new LogFilterRule(LogLevel.WARN, List.of(), List.of(Pattern.compile("health"))),
                new ApiLogFormatter(logging),
                false);

        events.stdout("api", event("req-1", "REQUEST", "/orders"));
        events.stdout("api", new LogEvent(
                Instant.now(), LogLevel.ERROR, "health check", "health check", true,
                "req-2", "/health", "GET", 500, null, null, null));
        assertEquals("", out.toString(StandardCharsets.UTF_8));

        events.stdout("api", new LogEvent(
                Instant.now(), LogLevel.ERROR, "boom", "boom", true,
                "req-3", "/orders", "POST", 500, null, "err", null));
        assertEquals("[api] boom\n", out.toString(StandardCharsets.UTF_8));
    }

    private static ConsoleAppEvents events(boolean failedOnly) {
        FrameworkConfig.Logging logging = new FrameworkConfig.Logging();
        logging.colors = false;
        return new ConsoleAppEvents(
                new LogFilterRule(LogLevel.ALL, List.of(), List.of()),
                new ApiLogFormatter(logging),
                failedOnly);
    }

    private static LogEvent event(String requestId, String message, String uri) {
        return new LogEvent(
                Instant.now(),
                LogLevel.INFO,
                message,
                message + " " + uri,
                true,
                requestId,
                uri,
                "GET",
                200,
                null,
                null,
                null);
    }
}
