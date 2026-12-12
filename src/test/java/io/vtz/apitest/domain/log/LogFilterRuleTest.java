package io.vtz.apitest.domain.log;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogFilterRuleTest {
    @Test
    void filtersByLevelAndPatterns() {
        LogFilterRule rule = new LogFilterRule(
                LogLevel.WARN,
                List.of(Pattern.compile("payment")),
                List.of(Pattern.compile("health")));

        assertTrue(rule.includes(event(LogLevel.ERROR, "payment failed")));
        assertFalse(rule.includes(event(LogLevel.INFO, "payment info")));
        assertFalse(rule.includes(event(LogLevel.ERROR, "health payment")));
        assertFalse(rule.includes(event(LogLevel.ERROR, "other failure")));
    }

    @Test
    void matchesLevelDirectlyWhenNoRegexFiltersAreConfigured() {
        LogFilterRule rule = new LogFilterRule(LogLevel.WARN, List.of(), List.of());

        assertTrue(rule.includes(event(LogLevel.WARN, null)));
        assertTrue(rule.includes(event(LogLevel.ERROR, "err")));
        assertFalse(rule.includes(event(LogLevel.INFO, "info")));
        assertFalse(rule.includes(null));
    }

    @Test
    void literalFastPathPreservesCaseAndMatchesAcrossIndividualFields() {
        LogFilterRule caseSensitive = new LogFilterRule(
                LogLevel.ALL,
                List.of(Pattern.compile("orders")),
                List.of(Pattern.compile("health")));

        assertTrue(caseSensitive.includes(structured(LogLevel.INFO, "REQUEST", "/api/v1/orders", "GET", null, null, "{}")));
        assertFalse(caseSensitive.includes(structured(LogLevel.INFO, "REQUEST", "/api/v1/ORDERS", "GET", null, null, "{}")));
        assertFalse(caseSensitive.includes(structured(LogLevel.INFO, "REQUEST", "/health/orders", "GET", null, null, "{}")));
        assertTrue(caseSensitive.includes(structured(LogLevel.INFO, "REQUEST", "/HEALTH/orders", "GET", null, null, "{}")));

        LogFilterRule caseInsensitive = new LogFilterRule(
                LogLevel.ALL,
                List.of(Pattern.compile("(?i)orders")),
                List.of(Pattern.compile("health", Pattern.CASE_INSENSITIVE)));

        assertTrue(caseInsensitive.includes(structured(LogLevel.INFO, "REQUEST", "/api/v1/ORDERS", "GET", null, null, "{}")));
        assertFalse(caseInsensitive.includes(structured(LogLevel.INFO, "REQUEST", "/HEALTH/orders", "GET", null, null, "{}")));
    }

    @Test
    void fallsBackToSearchableTextForSpacedLiteralsAndRegexPatterns() {
        LogFilterRule spacedLiteral = new LogFilterRule(
                LogLevel.ALL,
                List.of(Pattern.compile("/orders POST")),
                List.of());
        LogFilterRule regexRule = new LogFilterRule(
                LogLevel.ALL,
                List.of(Pattern.compile("^REQUEST.*\\d+$")),
                List.of(Pattern.compile("skip|drop")));

        LogEvent postOrders = structured(LogLevel.INFO, "REQUEST", "/orders", "POST", null, null, "{}");
        assertTrue(spacedLiteral.includes(postOrders));
        assertTrue(regexRule.includes(structured(LogLevel.INFO, "REQUEST", "/orders", "GET", null, null, "id=42")));
        assertFalse(regexRule.includes(structured(LogLevel.INFO, "REQUEST", "/orders", "GET", null, null, "drop 42")));
        assertEquals(LogLevel.ALL, regexRule.minimumLevel());
    }

    private static LogEvent event(LogLevel level, String raw) {
        return new LogEvent(Instant.now(), level, raw, raw, true, null, null, null, null, null, null, null);
    }

    private static LogEvent structured(
            LogLevel level,
            String message,
            String uri,
            String method,
            String sql,
            String error,
            String raw) {
        return new LogEvent(Instant.now(), level, message, raw, true, null, uri, method, null, sql, error, null);
    }
}
