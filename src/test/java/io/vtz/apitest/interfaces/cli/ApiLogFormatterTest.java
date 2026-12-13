package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.log.LogLevel;
import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import io.vtz.apitest.infrastructure.log.JsonLogParser;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiLogFormatterTest {
    private static final char ESC = 27;
    private static final String RESET = sgr("0");
    private static final String STATUS_ERROR = sgr("31", "1");
    private static final String STATUS_OK = sgr("32");
    private static final String BRIGHT_BLUE = sgr("94");
    private static final String BRIGHT_WHITE_DIMMED = sgr("97") + sgr("2");
    private static final String BRIGHT_RED = sgr("91");
    private static final String MAGENTA = sgr("35");
    private static final String BRIGHT_CYAN = sgr("96");
    private static final String BLUE = sgr("34");
    private static final String ERROR_JSON = "{\"level\":\"ERROR\",\"msg\":\"boom\"}";

    private static String sgr(String... codes) {
        StringBuilder out = new StringBuilder();
        for (String code : codes) {
            out.append(ESC).append('[').append(code).append('m');
        }
        return out.toString();
    }

    private static String apiLine(String json) {
        return new ApiLogFormatter(new FrameworkConfig.Logging()).apiLine(new JsonLogParser().parse(json));
    }

    private static String apiLine(String json, FrameworkConfig.Logging logging) {
        return new ApiLogFormatter(logging).apiLine(new JsonLogParser().parse(json));
    }

    private static FrameworkConfig.Logging logging(boolean colors, String level, String color) {
        FrameworkConfig.Logging logging = new FrameworkConfig.Logging();
        logging.colors = colors;
        logging.jsonLogColors = new LinkedHashMap<>();
        logging.jsonLogTypeColors = new LinkedHashMap<>();
        logging.jsonLogColors.put(level, color);
        return logging;
    }

    private static String baseOf(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ESC) {
            int m = line.indexOf('m', i);
            if (m < 0) {
                break;
            }
            i = m + 1;
        }
        return line.substring(0, i);
    }

    private static int escapeCount(String line) {
        int count = 0;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == ESC) {
                count++;
            }
        }
        return count;
    }

    private static void assertHighlighted(String line, String token) {
        int i = line.indexOf(token);
        assertTrue(i > 0, () -> "token not found: <" + token + "> in " + line);
        assertEquals('m', line.charAt(i - 1), () -> "token not opened by a color: " + line);
        String after = line.substring(i + token.length());
        assertTrue(after.startsWith(RESET + baseOf(line)),
                () -> "token not closed by RESET+base (leak): " + line);
    }

    @Test
    void wrapsWholeLineInConfigurableBaseWithTrailingReset() {
        String line = apiLine(ERROR_JSON);
        assertEquals(baseOf(line) + "[api] " + ERROR_JSON + RESET, line);
    }

    @Test
    void baseColorFollowsConfiguration() {
        LogEvent event = new JsonLogParser().parse(ERROR_JSON);
        String red = new ApiLogFormatter(logging(true, "ERROR", "red")).apiLine(event);
        String magenta = new ApiLogFormatter(logging(true, "ERROR", "magenta")).apiLine(event);

        assertNotEquals(baseOf(red), baseOf(magenta), "configured color should change the base tint");
        assertEquals(red.substring(baseOf(red).length()), magenta.substring(baseOf(magenta).length()));
    }

    @Test
    void baseColorPrefersTypeConfigurationOverLevelConfiguration() {
        FrameworkConfig.Logging logging = new FrameworkConfig.Logging();
        logging.jsonLogColors = new LinkedHashMap<>(Map.of("INFO", "green"));
        logging.jsonLogTypeColors = new LinkedHashMap<>(Map.of(
                "apiSql", "bright-blue",
                "apiRequest", "bright-white dimmed"));

        String sqlLine = apiLine("{\"level\":\"INFO\",\"msg\":\"SQL\",\"sql\":\"SELECT 1\"}", logging);
        String requestLine = apiLine("{\"level\":\"INFO\",\"msg\":\"REQUEST\",\"status\":200}", logging);

        assertEquals(BRIGHT_BLUE, baseOf(sqlLine));
        assertEquals(BRIGHT_WHITE_DIMMED, baseOf(requestLine));
    }

    @Test
    void unknownConfiguredColorLeavesLineUncolored() {
        String line = new ApiLogFormatter(logging(true, "ERROR", "brand-red"))
                .apiLine(new JsonLogParser().parse(ERROR_JSON));
        assertEquals("[api] " + ERROR_JSON, line);
        assertEquals(0, escapeCount(line));
    }

    @Test
    void disabledColorsLeaveLineUncolored() {
        String line = new ApiLogFormatter(logging(false, "ERROR", "red"))
                .apiLine(new JsonLogParser().parse(ERROR_JSON));
        assertEquals("[api] " + ERROR_JSON, line);
        assertEquals(0, escapeCount(line));
    }

    @Test
    void unstructuredLogsAreLeftUncolored() {
        LogEvent event = new LogEvent(
                Instant.parse("2026-07-08T00:00:00Z"), LogLevel.ERROR, "not-json", "not-json",
                false, null, null, null, null, null, null, null);
        assertEquals("[api] not-json", new ApiLogFormatter(logging(true, "ERROR", "red")).apiLine(event));
    }

    @Test
    void highlightsSqlQueryValue() {
        String line = apiLine("{\"level\":\"INFO\",\"msg\":\"SQL exec\",\"sql\":\"SELECT 1\"}");
        assertHighlighted(line, "SELECT 1");
        assertTrue(line.endsWith(RESET), line);
    }

    @Test
    void highlightsSqlValueContainingJsonEscapes() {
        String quotes = apiLine("{\"level\":\"INFO\",\"msg\":\"SQL\",\"sql\":\"SELECT \\\"x\\\"\"}");
        assertHighlighted(quotes, "SELECT \\\"x\\\"");

        String backslashAndNewline = apiLine("{\"level\":\"INFO\",\"msg\":\"SQL\",\"sql\":\"SELECT 'a\\\\b'\\nWHERE 1=1\"}");
        assertHighlighted(backslashAndNewline, "SELECT 'a\\\\b'\\nWHERE 1=1");
    }

    @Test
    void highlightsSqlFieldValueNotItsOccurrenceInMessage() {
        String line = apiLine("{\"level\":\"INFO\",\"msg\":\"ran SELECT 1 now\",\"sql\":\"SELECT 1\"}");
        assertTrue(line.contains("\"msg\":\"ran SELECT 1 now\""), "msg text must stay plain: " + line);
        assertTrue(line.contains("\"sql\":\"" + sgr("93") + "SELECT 1" + RESET), "sql field must be highlighted: " + line);
    }

    @Test
    void highlightsRowsAffected() {
        String line = apiLine("{\"level\":\"INFO\",\"msg\":\"SQL\",\"sql\":\"SELECT 1\",\"rows_affected\":42}");
        assertHighlighted(line, "42");
    }

    @Test
    void highlightsSqlAndRowsAffectedRegardlessOfFieldOrder() {
        String line = apiLine("{\"level\":\"INFO\",\"msg\":\"SQL\",\"rows_affected\":42,\"sql\":\"SELECT 1\"}");
        assertHighlighted(line, "42");
        assertHighlighted(line, "SELECT 1");
        assertTrue(line.endsWith(RESET), line);
    }

    @Test
    void highlightsRowsAffectedFieldWhenSqlContainsRowsAffectedText() {
        String line = apiLine("{\"level\":\"INFO\",\"msg\":\"SQL\",\"sql\":\"SELECT '\\\"rows_affected\\\":42'\",\"rows_affected\":7}");
        assertHighlighted(line, "7");
    }

    @Test
    void highlightColorsFollowConfiguration() {
        FrameworkConfig.Logging logging = new FrameworkConfig.Logging();
        logging.jsonLogHighlightColors = new LinkedHashMap<>(Map.of(
                "sql", "magenta",
                "rowsAffected", "bright-cyan",
                "statusOk", "blue",
                "statusError", "bright-red"));

        String sqlLine = apiLine(
                "{\"level\":\"INFO\",\"msg\":\"SQL\",\"sql\":\"SELECT 1\",\"rows_affected\":42}",
                logging);
        assertTrue(sqlLine.contains("\"sql\":\"" + MAGENTA + "SELECT 1" + RESET), sqlLine);
        assertTrue(sqlLine.contains("\"rows_affected\":" + BRIGHT_CYAN + "42" + RESET), sqlLine);

        String okLine = apiLine("{\"level\":\"INFO\",\"msg\":\"REQUEST\",\"status\":200}", logging);
        assertTrue(okLine.contains(BLUE + "200" + RESET), okLine);

        String errorLine = apiLine("{\"level\":\"INFO\",\"msg\":\"REQUEST\",\"status\":500}", logging);
        assertTrue(errorLine.contains(BRIGHT_RED + "500" + RESET), errorLine);
    }

    @Test
    void highlightsStatusByThreshold() {
        assertStatusColor(199, STATUS_OK);
        assertStatusColor(399, STATUS_OK);
        assertStatusColor(400, STATUS_ERROR);
        assertStatusColor(500, STATUS_ERROR);
    }

    private static void assertStatusColor(int status, String expectedColor) {
        String line = apiLine("{\"level\":\"INFO\",\"msg\":\"REQUEST\",\"status\":" + status + "}");
        assertTrue(line.contains(expectedColor + status + RESET),
                () -> "status " + status + " wrong color in " + line);
        assertTrue(line.endsWith(RESET), line);
    }

    @Test
    void toleratesWhitespaceAfterColonInStatus() {
        String line = apiLine("{\"level\":\"INFO\",\"msg\":\"REQUEST\",\"status\": 404}");
        assertTrue(line.contains(STATUS_ERROR + "404" + RESET), line);
    }

    @Test
    void indentedApiLineUsesTwoSpacePrefix() {
        LogEvent event = new JsonLogParser().parse(ERROR_JSON);
        String line = new ApiLogFormatter(new FrameworkConfig.Logging()).indentedApiLine(event);
        assertTrue(line.startsWith(baseOf(line) + "  "), line);
        assertTrue(line.endsWith(RESET), line);
    }

    @Test
    void nullEventProducesPrefixOnly() {
        ApiLogFormatter formatter = new ApiLogFormatter(new FrameworkConfig.Logging());
        assertEquals("[api] ", formatter.apiLine(null));
        assertEquals("  ", formatter.indentedApiLine(null));
    }

    @Test
    void highlightsAreSuppressedWhenColorsDisabled() {
        String json = "{\"level\":\"INFO\",\"msg\":\"REQUEST\",\"status\":500}";
        String line = new ApiLogFormatter(logging(false, "INFO", "green"))
                .apiLine(new JsonLogParser().parse(json));
        assertEquals("[api] " + json, line);
        assertEquals(0, escapeCount(line));
    }

    @Test
    void doesNotInjectEscapeSequencesFromLogContent() {
        String malicious = "{\"level\":\"INFO\",\"msg\":\"SQL\"}" + ESC + "[5m PWNED";
        String line = apiLine(malicious);
        assertFalse(line.contains(ESC + "[5m"), "raw escape sequence leaked into output: " + line);
        assertTrue(line.contains("[5m PWNED"), "sanitized content should remain as plain text: " + line);
    }
}
