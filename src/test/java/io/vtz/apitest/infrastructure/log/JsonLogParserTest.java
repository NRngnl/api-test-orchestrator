package io.vtz.apitest.infrastructure.log;

import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.log.LogLevel;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonLogParserTest {
    private final JsonLogParser parser = new JsonLogParser();

    @Test
    void parsesTopLevelFieldsAndSkipsNestedContainers() {
        String line = "  {\"time\":\"2026-07-08T01:02:03Z\",\"level\":\"warn\",\"msg\":\"SQL\","
                + "\"extra\":{\"msg\":\"inner\",\"status\":999,\"rows_affected\":77},"
                + "\"request_id\":\"req-1\",\"uri\":\"/items?a=1\",\"method\":\"POST\","
                + "\"status\":201,\"sql\":\"SELECT 1\",\"err\":\"none\",\"rows_affected\":42,"
                + "\"tags\":[\"a\",\"b\"]}";

        LogEvent event = parser.parse(line);

        assertTrue(event.structured());
        assertEquals(Instant.parse("2026-07-08T01:02:03Z"), event.timestamp());
        assertEquals(LogLevel.WARN, event.level());
        assertEquals("SQL", event.message());
        assertEquals("req-1", event.requestId());
        assertEquals("/items?a=1", event.uri());
        assertEquals("POST", event.method());
        assertEquals(201, event.status());
        assertEquals("SELECT 1", event.sql());
        assertEquals("none", event.error());
        assertEquals(42L, event.rowsAffected());
    }

    @Test
    void fastRejectsPlainTextAndMalformedJsonAsUnstructured() {
        for (String line : new String[] {null, "", "   plain text line", "[1, 2]", "{\"level\":\"INFO\",\"msg\":"}) {
            LogEvent event = parser.parse(line);
            assertFalse(event.structured(), () -> "expected unstructured for: " + line);
            assertEquals(LogLevel.INFO, event.level());
            assertEquals(line, event.message());
            assertEquals(line, event.raw());
            assertNull(event.requestId());
        }
    }

    @Test
    void toleratesTrailingBytesAfterClosingBrace() {
        LogEvent event = parser.parse("{\"level\":\"ERROR\",\"msg\":\"boom\"} trailing");

        assertTrue(event.structured());
        assertEquals(LogLevel.ERROR, event.level());
        assertEquals("boom", event.message());
    }

    @Test
    void parsesUtcIsoTimestampsIncludingLeapDaysAndFractionalNanos() {
        LogEvent leap = parser.parse("{\"time\":\"2024-02-29T23:59:59.123456789Z\",\"level\":\"info\",\"status\":200}");
        LogEvent shortFrac = parser.parse("{\"time\":\"2000-02-29T00:00:00.1Z\",\"level\":\"warning\",\"status\":503}");
        LogEvent invalidDate = parser.parse("{\"time\":\"2026-02-30T00:00:00Z\",\"level\":\"debug\",\"status\":999}");

        assertEquals(Instant.parse("2024-02-29T23:59:59.123456789Z"), leap.timestamp());
        assertEquals(LogLevel.INFO, leap.level());
        assertEquals(200, leap.status());

        assertEquals(Instant.parse("2000-02-29T00:00:00.1Z"), shortFrac.timestamp());
        assertEquals(LogLevel.WARN, shortFrac.level());
        assertEquals(503, shortFrac.status());

        assertTrue(invalidDate.structured());
        assertEquals(LogLevel.DEBUG, invalidDate.level());
        assertEquals(999, invalidDate.status());
    }
}
