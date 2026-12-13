package io.vtz.apitest.infrastructure.log;

import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.log.LogLevel;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestLogCorrelatorTest {
    @Test
    void correlatesRequestLogsByFailureUrl() {
        RequestLogCorrelator correlator = new RequestLogCorrelator();
        correlator.accept(event("token claims", "abc", "/api/v1/test?id=1", null));
        correlator.accept(event("REQUEST", "abc", "/api/v1/test?id=1", 500));

        var result = correlator.findByFailureUrl("http://localhost:1323/api/v1/test?id=1");

        assertTrue(result.isPresent());
        assertEquals(2, result.get().size());
    }

    @Test
    void returnsImmutableSnapshotForFailureUrlLogs() {
        RequestLogCorrelator correlator = new RequestLogCorrelator();
        correlator.accept(event("REQUEST", "abc", "/api/v1/test?id=1", 500));

        var result = correlator.findByFailureUrl("http://localhost:1323/api/v1/test?id=1").orElseThrow();

        correlator.accept(event("later", "abc", "/api/v1/test?id=1", null));

        assertEquals(1, result.size());
        assertThrows(UnsupportedOperationException.class, result::clear);
        assertEquals(2, correlator.findByFailureUrl("http://localhost:1323/api/v1/test?id=1").orElseThrow().size());
    }

    @Test
    void evictsOldestRequestAndPrunesStaleUrisWhenBounded() {
        RequestLogCorrelator correlator = new RequestLogCorrelator(2);
        correlator.accept(event("REQUEST", "req-1", "/one", 200));
        correlator.accept(event("REQUEST", "req-2", "/two", 200));
        correlator.accept(event("REQUEST", "req-3", "/shared", 200));

        assertTrue(correlator.findByFailureUrl("http://localhost:1323/one").isEmpty());
        assertEquals(1, correlator.findByFailureUrl("http://localhost:1323/two").orElseThrow().size());
        assertEquals(1, correlator.findByFailureUrl("http://localhost:1323/shared").orElseThrow().size());

        correlator.accept(event("REQUEST", "req-4", "/shared", 500));
        correlator.accept(event("REQUEST", "req-5", "/five", 200));

        assertTrue(correlator.findByFailureUrl("http://localhost:1323/two").isEmpty());
        assertEquals("req-4", correlator.findByFailureUrl("http://localhost:1323/shared").orElseThrow().getFirst().requestId());
        assertEquals("req-5", correlator.lastRequestLogs().getFirst().requestId());
    }

    @Test
    void capsStoredEventsPerRequestIdAndRetainsMostRecent() {
        RequestLogCorrelator correlator = new RequestLogCorrelator(4);
        int overflow = 50;
        int total = RequestLogCorrelator.MAX_EVENTS_PER_REQUEST + overflow;
        correlator.accept(event("REQUEST", "constant-id", "/api/v1/stream", 200));
        for (int i = 1; i < total; i++) {
            correlator.accept(event("line-" + i, "constant-id", null, null));
        }

        var latest = correlator.lastRequestLogs();
        assertEquals(RequestLogCorrelator.MAX_EVENTS_PER_REQUEST, latest.size());
        assertEquals("line-" + overflow, latest.getFirst().message());
        assertEquals("line-" + (total - 1), latest.getLast().message());

        var byUrl = correlator.findByFailureUrl("http://localhost:1323/api/v1/stream").orElseThrow();
        assertEquals(latest, byUrl);
    }

    private static LogEvent event(String message, String requestId, String uri, Integer status) {
        return new LogEvent(
                Instant.now(),
                LogLevel.INFO,
                message,
                message,
                true,
                requestId,
                uri,
                "GET",
                status,
                null,
                null,
                null);
    }
}
