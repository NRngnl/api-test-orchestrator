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
        LogType type = LogType.classify(event);
        String base = baseColor(event, type);
        if (base == null) {
            return prefix + body;
        }
        String highlighted = highlight(body, type, event, base);
        return base + prefix + highlighted + RESET;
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
        if (!colors || event == null || !event.structured()) {
            return null;
        }
        String style = type == null ? null : typeBaseColors.get(type);
        if (style != null) {
            return style;
        }
        return event.level() == null ? null : levelBaseColors.get(event.level());
    }

    private String highlight(String body, LogType type, LogEvent event, String base) {
        return switch (type) {
            case API_SQL -> highlightRows(highlightSql(body, event, base), event, base);
            case API_REQUEST -> highlightStatus(body, event, base);
            default -> body;
        };
    }

    private String highlightSql(String body, LogEvent event, String base) {
        String sql = event.sql();
        if (sql == null || sql.isBlank() || sqlHighlightColor == null) {
            return body;
        }
        String encoded = encodeJsonString(sql);
        if (encoded == null) {
            return body;
        }
        String keyToken = "\"sql\":";
        int keyIndex = body.indexOf(keyToken + encoded);
        if (keyIndex < 0) {
            return body;
        }
        int valueStart = keyIndex + keyToken.length() + 1;
        int valueLength = encoded.length() - 2;
        return wrap(body, valueStart, valueLength, sqlHighlightColor, base);
    }

    private static String encodeJsonString(String value) {
        if (!needsJsonEscape(value)) {
            return "\"" + value + "\"";
        }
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

    private String highlightRows(String body, LogEvent event, String base) {
        Long rows = event.rowsAffected();
        if (rows == null || rowsHighlightColor == null) {
            return body;
        }
        return highlightNumber(body, "rows_affected", Long.toString(rows), rowsHighlightColor, base);
    }

    private String highlightStatus(String body, LogEvent event, String base) {
        Integer status = event.status();
        if (status == null) {
            return body;
        }
        String color = status >= STATUS_ERROR_THRESHOLD ? statusErrorHighlightColor : statusOkHighlightColor;
        if (color == null) {
            return body;
        }
        return highlightNumber(body, "status", Integer.toString(status), color, base);
    }

    private static String highlightNumber(String body, String key, String value, String color, String base) {
        String keyToken = "\"" + key + "\":";
        int keyIndex = body.indexOf(keyToken);
        if (keyIndex < 0) {
            return body;
        }
        int valueStart = keyIndex + keyToken.length();
        while (valueStart < body.length() && Character.isWhitespace(body.charAt(valueStart))) {
            valueStart++;
        }
        if (!body.startsWith(value, valueStart)) {
            return body;
        }
        return wrap(body, valueStart, value.length(), color, base);
    }

    private static String wrap(String body, int start, int length, String color, String base) {
        int end = start + length;
        return body.substring(0, start)
                + color + body.substring(start, end) + RESET + base
                + body.substring(end);
    }

    private static Map<LogType, String> resolveTypeColors(Map<String, String> configuredTypes) {
        Map<LogType, String> resolved = new EnumMap<>(LogType.class);
        for (LogType type : LogType.values()) {
            String configured = configuredValue(configuredTypes, type.name());
            if (configured == null) {
                configured = configuredValue(configuredTypes, typeKey(type));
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
        for (LogLevel level : LogLevel.values()) {
            String configured = configuredValue(configuredLevels, level.name());
            if (configured == null) {
                configured = configuredValue(configuredLevels, level.name().toLowerCase(Locale.ROOT));
            }
            String style = toAnsiStyle(configured);
            if (style != null) {
                resolved.put(level, style);
            }
        }
        return resolved;
    }

    private static String resolveStyle(Map<String, String> values, String key) {
        return toAnsiStyle(configuredValue(values, key));
    }

    private static String toAnsiStyle(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        String key = configured.trim()
                .replace('-', '_')
                .replace(' ', '_')
                .toUpperCase(Locale.ROOT);
        String directColor = ANSI_COLORS.get(key);
        if (directColor != null) {
            return directColor;
        }
        StringBuilder style = new StringBuilder();
        boolean hasColor = false;
        for (String token : configured.trim().split("[,\\s]+")) {
            if (token.isBlank()) {
                continue;
            }
            String normalized = token.trim().replace('-', '_').toUpperCase(Locale.ROOT);
            if ("BOLD".equals(normalized)) {
                style.append(BOLD);
                continue;
            }
            if ("DIM".equals(normalized) || "DIMMED".equals(normalized)) {
                style.append(DIMMED);
                continue;
            }
            String color = ANSI_COLORS.get(normalized);
            if (color != null) {
                style.append(color);
                hasColor = true;
            }
        }
        return hasColor ? style.toString() : null;
    }

    private static String configuredValue(Map<String, String> values, String key) {
        if (values == null || key == null) {
            return null;
        }
        String configured = values.get(key);
        if (configured != null) {
            return configured;
        }
        String normalizedKey = normalizeKey(key);
        return values.entrySet().stream()
                .filter(entry -> normalizeKey(entry.getKey()).equals(normalizedKey))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    private static String typeKey(LogType type) {
        String[] words = type.name().toLowerCase(Locale.ROOT).split("_");
        StringBuilder key = new StringBuilder(words[0]);
        for (int i = 1; i < words.length; i++) {
            key.append(words[i].substring(0, 1).toUpperCase(Locale.ROOT)).append(words[i].substring(1));
        }
        return key.toString();
    }

    private static String normalizeKey(String key) {
        return key == null ? "" : key.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }
}
