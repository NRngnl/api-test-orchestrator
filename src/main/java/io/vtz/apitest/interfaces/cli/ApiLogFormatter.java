package io.vtz.apitest.interfaces.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.log.LogLevel;
import io.vtz.apitest.domain.log.LogType;
import io.vtz.apitest.infrastructure.config.FrameworkConfig;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

public final class ApiLogFormatter {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String CSI = ((char) 27) + "[";
    private static final String RESET = CSI + "0m";
    private static final String BOLD = CSI + "1m";
    private static final String DIMMED = CSI + "2m";
    private static final String SQL_HIGHLIGHT = "sql";
    private static final String ROWS_HIGHLIGHT = "rowsAffected";
    private static final String STATUS_OK_HIGHLIGHT = "statusOk";
    private static final String STATUS_ERROR_HIGHLIGHT = "statusError";
    private static final String SQL_KEY_TOKEN = "\"sql\":";
    private static final String ROWS_KEY_TOKEN = "\"rows_affected\":";
    private static final String STATUS_KEY_TOKEN = "\"status\":";
    private static final String MIN_LONG_TEXT = Long.toString(Long.MIN_VALUE);
    private static final int STATUS_ERROR_THRESHOLD = 400;

    private static final Map<String, String> ANSI_COLORS = Map.ofEntries(
            Map.entry("BLACK", CSI + "30m"),
            Map.entry("RED", CSI + "31m"),
            Map.entry("GREEN", CSI + "32m"),
            Map.entry("YELLOW", CSI + "33m"),
            Map.entry("BLUE", CSI + "34m"),
            Map.entry("MAGENTA", CSI + "35m"),
            Map.entry("CYAN", CSI + "36m"),
            Map.entry("WHITE", CSI + "37m"),
            Map.entry("BRIGHT_BLACK", CSI + "90m"),
            Map.entry("BRIGHT_RED", CSI + "91m"),
            Map.entry("BRIGHT_GREEN", CSI + "92m"),
            Map.entry("BRIGHT_YELLOW", CSI + "93m"),
            Map.entry("BRIGHT_BLUE", CSI + "94m"),
            Map.entry("BRIGHT_MAGENTA", CSI + "95m"),
            Map.entry("BRIGHT_CYAN", CSI + "96m"),
            Map.entry("BRIGHT_WHITE", CSI + "97m"));

    private final boolean colors;
    private final Map<LogType, String> typeBaseColors;
    private final Map<LogLevel, String> levelBaseColors;
    private final String sqlHighlightColor;
    private final String rowsHighlightColor;
    private final String statusOkHighlightColor;
    private final String statusErrorHighlightColor;

    public ApiLogFormatter(FrameworkConfig.Logging logging) {
        FrameworkConfig.Logging effective = logging == null ? new FrameworkConfig.Logging() : logging;
        this.colors = effective.colors;
        this.typeBaseColors = resolveTypeColors(effective.jsonLogTypeColors);
        this.levelBaseColors = resolveLevelColors(effective.jsonLogColors);
        this.sqlHighlightColor = resolveStyle(effective.jsonLogHighlightColors, SQL_HIGHLIGHT);
        this.rowsHighlightColor = resolveStyle(effective.jsonLogHighlightColors, ROWS_HIGHLIGHT);
        this.statusOkHighlightColor = resolveStyle(effective.jsonLogHighlightColors, STATUS_OK_HIGHLIGHT);
        this.statusErrorHighlightColor = resolveStyle(effective.jsonLogHighlightColors, STATUS_ERROR_HIGHLIGHT);
    }

    String apiLine(LogEvent event) {
        return format("[api] ", event);
    }

    String indentedApiLine(LogEvent event) {
        return format("  ", event);
    }

    public String line(String prefix, LogEvent event) {
        return format(prefix == null ? "" : prefix, event);
    }

    private String format(String prefix, LogEvent event) {
        String body = sanitize(event == null || event.raw() == null ? "" : event.raw());
        if (!colors || event == null || !event.structured()) {
            return prefix.isEmpty() ? body : prefix + body;
        }
        LogType type = LogType.classify(event);
        String base = baseColor(event, type);
        if (base == null) {
            return prefix.isEmpty() ? body : prefix + body;
        }
        return formatColored(prefix, body, type, event, base);
    }

    private static String sanitize(String text) {
        StringBuilder cleaned = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean control = c < 0x20 && c != '\t';
            if (control && cleaned == null) {
                cleaned = new StringBuilder(text.length()).append(text, 0, i);
            } else if (cleaned != null && !control) {
                cleaned.append(c);
            }
        }
        return cleaned == null ? text : cleaned.toString();
    }

    private String baseColor(LogEvent event, LogType type) {
        String style = type == null ? null : typeBaseColors.get(type);
        if (style != null) {
            return style;
        }
        return event.level() == null ? null : levelBaseColors.get(event.level());
    }

    private String formatColored(String prefix, String body, LogType type, LogEvent event, String base) {
        return switch (type) {
            case API_SQL -> formatSql(prefix, body, event, base);
            case API_REQUEST -> formatRequest(prefix, body, event, base);
            default -> formatPlainColored(prefix, body, base);
        };
    }

    private static String formatPlainColored(String prefix, String body, String base) {
        return base + prefix + body + RESET;
    }

    private String formatSql(String prefix, String body, LogEvent event, String base) {
        long sqlSpan = findSqlSpan(body, event.sql());
        long rowsSpan = findRowsSpan(body, event.rowsAffected());
        if (sqlSpan < 0 && rowsSpan < 0) {
            return formatPlainColored(prefix, body, base);
        }
        if (sqlSpan >= 0 && rowsSpan < 0) {
            return formatOneSpan(prefix, body, base, spanStart(sqlSpan), spanEnd(sqlSpan), sqlHighlightColor);
        }
        if (rowsSpan >= 0 && sqlSpan < 0) {
            return formatOneSpan(prefix, body, base, spanStart(rowsSpan), spanEnd(rowsSpan), rowsHighlightColor);
        }
        int sqlStart = spanStart(sqlSpan);
        int sqlEnd = spanEnd(sqlSpan);
        int rowsStart = spanStart(rowsSpan);
        int rowsEnd = spanEnd(rowsSpan);
        if (rowsStart >= sqlStart && rowsStart < sqlEnd) {
            long afterSqlRows = findNumberSpan(body, ROWS_KEY_TOKEN, event.rowsAffected(), sqlEnd);
            if (afterSqlRows < 0) {
                return formatOneSpan(prefix, body, base, sqlStart, sqlEnd, sqlHighlightColor);
            }
            rowsStart = spanStart(afterSqlRows);
            rowsEnd = spanEnd(afterSqlRows);
        }
        if (sqlStart < rowsStart) {
            return formatTwoSpans(prefix, body, base, sqlStart, sqlEnd, sqlHighlightColor, rowsStart, rowsEnd, rowsHighlightColor);
        }
        return formatTwoSpans(prefix, body, base, rowsStart, rowsEnd, rowsHighlightColor, sqlStart, sqlEnd, sqlHighlightColor);
    }

    private String formatRequest(String prefix, String body, LogEvent event, String base) {
        Integer status = event.status();
        if (status == null) {
            return formatPlainColored(prefix, body, base);
        }
        String color = status >= STATUS_ERROR_THRESHOLD ? statusErrorHighlightColor : statusOkHighlightColor;
        if (color == null) {
            return formatPlainColored(prefix, body, base);
        }
        long span = findNumberSpan(body, STATUS_KEY_TOKEN, status.longValue(), 0);
        if (span < 0) {
            return formatPlainColored(prefix, body, base);
        }
        return formatOneSpan(prefix, body, base, spanStart(span), spanEnd(span), color);
    }

    private static String formatOneSpan(
            String prefix,
            String body,
            String base,
            int start,
            int end,
            String color) {
        return base + prefix + body.substring(0, start)
                + color + body.substring(start, end) + RESET + base
                + body.substring(end) + RESET;
    }

    private static String formatTwoSpans(
            String prefix,
            String body,
            String base,
            int firstStart,
            int firstEnd,
            String firstColor,
            int secondStart,
            int secondEnd,
            String secondColor) {
        return base + prefix + body.substring(0, firstStart)
                + firstColor + body.substring(firstStart, firstEnd) + RESET + base
                + body.substring(firstEnd, secondStart)
                + secondColor + body.substring(secondStart, secondEnd) + RESET + base
                + body.substring(secondEnd) + RESET;
    }

    private long findSqlSpan(String body, String sql) {
        if (sql == null || sql.isBlank() || sqlHighlightColor == null) {
            return -1L;
        }
        if (!needsJsonEscape(sql)) {
            int sqlLen = sql.length();
            int from = 0;
            while (true) {
                int keyIndex = body.indexOf(SQL_KEY_TOKEN, from);
                if (keyIndex < 0) {
                    return -1L;
                }
                int quoteStart = keyIndex + SQL_KEY_TOKEN.length();
                int valueStart = quoteStart + 1;
                int quoteEnd = valueStart + sqlLen;
                if (quoteEnd < body.length()
                        && body.charAt(quoteStart) == '"'
                        && body.charAt(quoteEnd) == '"'
                        && body.regionMatches(valueStart, sql, 0, sqlLen)) {
                    return packSpan(valueStart, quoteEnd);
                }
                from = keyIndex + 1;
            }
        }
        String encoded = encodeJsonString(sql);
        if (encoded == null) {
            return -1L;
        }
        int encodedLen = encoded.length();
        int from = 0;
        while (true) {
            int keyIndex = body.indexOf(SQL_KEY_TOKEN, from);
            if (keyIndex < 0) {
                return -1L;
            }
            int valueOffset = keyIndex + SQL_KEY_TOKEN.length();
            if (body.startsWith(encoded, valueOffset)) {
                return packSpan(valueOffset + 1, valueOffset + encodedLen - 1);
            }
            from = keyIndex + 1;
        }
    }

    private long findRowsSpan(String body, Long rows) {
        if (rows == null || rowsHighlightColor == null) {
            return -1L;
        }
        return findNumberSpan(body, ROWS_KEY_TOKEN, rows.longValue(), 0);
    }

    private static long findNumberSpan(String body, String keyToken, long value, int fromIndex) {
        int keyIndex = body.indexOf(keyToken, fromIndex);
        if (keyIndex < 0) {
            return -1L;
        }
        int valueStart = keyIndex + keyToken.length();
        int bodyLen = body.length();
        while (valueStart < bodyLen && Character.isWhitespace(body.charAt(valueStart))) {
            valueStart++;
        }
        int valueEnd = matchLongAt(body, valueStart, value);
        return valueEnd < 0 ? -1L : packSpan(valueStart, valueEnd);
    }

    private static int matchLongAt(String body, int offset, long value) {
        if (value == Long.MIN_VALUE) {
            return body.startsWith(MIN_LONG_TEXT, offset) ? offset + MIN_LONG_TEXT.length() : -1;
        }
        int pos = offset;
        int bodyLen = body.length();
        if (value < 0) {
            if (pos >= bodyLen || body.charAt(pos) != '-') {
                return -1;
            }
            pos++;
            value = -value;
        }
        int digits = decimalLength(value);
        int end = pos + digits;
        if (end > bodyLen) {
            return -1;
        }
        long remaining = value;
        for (int i = end - 1; i >= pos; i--) {
            if (body.charAt(i) != (char) ('0' + (remaining % 10))) {
                return -1;
            }
            remaining /= 10;
        }
        return end;
    }

    private static int decimalLength(long positiveValue) {
        if (positiveValue < 10L) {
            return 1;
        }
        int len = 1;
        long threshold = 10L;
        while (len < 19 && positiveValue >= threshold) {
            len++;
            threshold *= 10L;
        }
        return positiveValue >= threshold ? 19 : len;
    }

    private static long packSpan(int start, int end) {
        return (((long) start) << 32) | (end & 0xFFFFFFFFL);
    }

    private static int spanStart(long packed) {
        return (int) (packed >>> 32);
    }

    private static int spanEnd(long packed) {
        return (int) packed;
    }

    private static String encodeJsonString(String value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static boolean needsJsonEscape(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\' || c < 0x20) {
                return true;
            }
        }
        return false;
    }

    private static Map<LogType, String> resolveTypeColors(Map<String, String> configuredTypes) {
        Map<LogType, String> resolved = new EnumMap<>(LogType.class);
        if (configuredTypes == null || configuredTypes.isEmpty()) {
            return resolved;
        }
        for (LogType type : LogType.values()) {
            String configured = configuredTypes.get(typeKey(type));
            if (configured == null) {
                configured = configuredTypes.get(type.name());
            }
            if (configured == null) {
                configured = normalizedLookup(configuredTypes, type.name());
            }
            String style = toAnsiStyle(configured);
            if (style != null) {
                resolved.put(type, style);
            }
        }
        return resolved;
    }

    private static Map<LogLevel, String> resolveLevelColors(Map<String, String> configuredLevels) {
        Map<LogLevel, String> resolved = new EnumMap<>(LogLevel.class);
        if (configuredLevels == null || configuredLevels.isEmpty()) {
            return resolved;
        }
        for (LogLevel level : LogLevel.values()) {
            String configured = configuredLevels.get(level.name());
            if (configured == null) {
                configured = configuredLevels.get(level.name().toLowerCase(Locale.ROOT));
            }
            if (configured == null) {
                configured = normalizedLookup(configuredLevels, level.name());
            }
            String style = toAnsiStyle(configured);
            if (style != null) {
                resolved.put(level, style);
            }
        }
        return resolved;
    }

    private static String resolveStyle(Map<String, String> values, String key) {
        if (values == null || key == null || values.isEmpty()) {
            return null;
        }
        String configured = values.get(key);
        if (configured == null) {
            configured = normalizedLookup(values, key);
        }
        return toAnsiStyle(configured);
    }

    private static String toAnsiStyle(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        String trimmed = configured.trim();
        String direct = ANSI_COLORS.get(toUpperSnake(trimmed));
        if (direct != null) {
            return direct;
        }
        StringBuilder style = new StringBuilder();
        boolean hasColor = false;
        int len = trimmed.length();
        int i = 0;
        while (i < len) {
            while (i < len && isSeparator(trimmed.charAt(i))) {
                i++;
            }
            int start = i;
            while (i < len && !isSeparator(trimmed.charAt(i))) {
                i++;
            }
            if (start < i) {
                String normalized = toUpperSnake(trimmed, start, i);
                if ("BOLD".equals(normalized)) {
                    style.append(BOLD);
                } else if ("DIM".equals(normalized) || "DIMMED".equals(normalized)) {
                    style.append(DIMMED);
                } else {
                    String color = ANSI_COLORS.get(normalized);
                    if (color != null) {
                        style.append(color);
                        hasColor = true;
                    }
                }
            }
        }
        return hasColor ? style.toString() : null;
    }

    private static boolean isSeparator(char c) {
        return c == ',' || Character.isWhitespace(c);
    }

    private static String toUpperSnake(String text) {
        return toUpperSnake(text, 0, text.length());
    }

    private static String toUpperSnake(String text, int start, int end) {
        StringBuilder sb = new StringBuilder(end - start);
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c == '-' || c == ' ') {
                sb.append('_');
            } else if (c >= 'a' && c <= 'z') {
                sb.append((char) (c - ('a' - 'A')));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String normalizedLookup(Map<String, String> values, String key) {
        String normalizedKey = normalizeKey(key);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (normalizeKey(entry.getKey()).equals(normalizedKey)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String typeKey(LogType type) {
        return switch (type) {
            case API_ERROR -> "apiError";
            case API_SQL -> "apiSql";
            case API_BODY_DUMP -> "apiBodyDump";
            case API_REQUEST -> "apiRequest";
            case API_GENERAL -> "apiGeneral";
        };
    }

    private static String normalizeKey(String key) {
        if (key == null || key.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                sb.append((char) (c + ('a' - 'A')));
            } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
