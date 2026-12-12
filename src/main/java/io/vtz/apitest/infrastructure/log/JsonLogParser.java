package io.vtz.apitest.infrastructure.log;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.log.LogLevel;

import java.io.IOException;
import java.time.Instant;

public class JsonLogParser {
    private static final long DAYS_0000_TO_1970 = 719528L;
    private static final JsonFactory JSON_FACTORY = JsonFactory.builder()
            .disable(JsonFactory.Feature.INTERN_FIELD_NAMES)
            .build();
    private static final Integer[] STATUS_CACHE = buildStatusCache();

    public LogEvent parse(String line) {
        if (line == null || line.isEmpty()) {
            return unstructured(line);
        }
        if (line.charAt(0) != '{' && firstNonWhitespace(line) != '{') {
            return unstructured(line);
        }
        try (JsonParser parser = JSON_FACTORY.createParser(line)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return unstructured(line);
            }
            String time = null;
            String level = null;
            String msg = null;
            String requestId = null;
            String uri = null;
            String method = null;
            Integer status = null;
            String sql = null;
            String err = null;
            Long rowsAffected = null;
            String field;
            while ((field = parser.nextFieldName()) != null) {
                JsonToken token = parser.nextToken();
                if (token == null) {
                    return unstructured(line);
                }
                switch (field) {
                    case "time" -> time = readText(parser, token);
                    case "level" -> level = readText(parser, token);
                    case "msg" -> msg = readText(parser, token);
                    case "request_id" -> requestId = readText(parser, token);
                    case "uri" -> uri = readText(parser, token);
                    case "method" -> method = readText(parser, token);
                    case "status" -> status = readInteger(parser, token);
                    case "sql" -> sql = readText(parser, token);
                    case "err" -> err = readText(parser, token);
                    case "rows_affected" -> rowsAffected = readLong(parser, token);
                    default -> skipContainer(parser, token);
                }
            }
            if (parser.currentToken() != JsonToken.END_OBJECT) {
                return unstructured(line);
            }
            return new LogEvent(
                    parseInstant(time),
                    parseLevel(level),
                    msg,
                    line,
                    true,
                    requestId,
                    uri,
                    method,
                    status,
                    sql,
                    err,
                    rowsAffected);
        } catch (Exception ignored) {
            return unstructured(line);
        }
    }

    private static LogEvent unstructured(String line) {
        return new LogEvent(
                Instant.now(),
                LogLevel.INFO,
                line,
                line,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static char firstNonWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c)) {
                return c;
            }
        }
        return '\0';
    }

    private static LogLevel parseLevel(String value) {
        if (value == null) {
            return LogLevel.ALL;
        }
        return switch (value) {
            case "INFO", "info" -> LogLevel.INFO;
            case "ERROR", "error" -> LogLevel.ERROR;
            case "WARN", "warn", "WARNING", "warning" -> LogLevel.WARN;
            case "DEBUG", "debug" -> LogLevel.DEBUG;
            default -> LogLevel.parse(value);
        };
    }

    private static void skipContainer(JsonParser parser, JsonToken token) throws IOException {
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            parser.skipChildren();
        }
    }

    private static String readText(JsonParser parser, JsonToken token) throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            parser.skipChildren();
            return "";
        }
        return token == JsonToken.VALUE_STRING ? parser.getText() : parser.getValueAsString();
    }

    private static Integer readInteger(JsonParser parser, JsonToken token) throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            parser.skipChildren();
            return 0;
        }
        int code = token.isNumeric() ? parser.getIntValue() : parser.getValueAsInt(0);
        return code >= 0 && code < STATUS_CACHE.length ? STATUS_CACHE[code] : Integer.valueOf(code);
    }

    private static Long readLong(JsonParser parser, JsonToken token) throws IOException {
        if (token.isNumeric()) {
            return parser.getLongValue();
        }
        skipContainer(parser, token);
        return null;
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return Instant.now();
        }
        Instant fast = tryFastParseUtcIso(value);
        if (fast != null) {
            return fast;
        }
        try {
            return Instant.parse(value);
        } catch (Exception ignored) {
            return Instant.now();
        }
    }

    private static Instant tryFastParseUtcIso(String value) {
        int len = value.length();
        if (len < 20
                || value.charAt(4) != '-'
                || value.charAt(7) != '-'
                || value.charAt(10) != 'T'
                || value.charAt(13) != ':'
                || value.charAt(16) != ':') {
            return null;
        }
        int year = parseDigits(value, 0, 4);
        int month = parseDigits(value, 5, 2);
        int day = parseDigits(value, 8, 2);
        int hour = parseDigits(value, 11, 2);
        int minute = parseDigits(value, 14, 2);
        int second = parseDigits(value, 17, 2);
        if (year < 0 || month < 1 || month > 12 || day < 1 || day > maxDayOfMonth(year, month)
                || hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 || second > 59) {
            return null;
        }
        int pos = 19;
        int nanos = 0;
        if (value.charAt(pos) == '.') {
            pos++;
            int digits = 0;
            int mult = 100_000_000;
            while (pos < len) {
                char c = value.charAt(pos);
                if (c < '0' || c > '9') {
                    break;
                }
                if (digits >= 9) {
                    return null;
                }
                nanos += (c - '0') * mult;
                mult /= 10;
                digits++;
                pos++;
            }
            if (digits == 0) {
                return null;
            }
        }
        if (pos != len - 1 || value.charAt(pos) != 'Z') {
            return null;
        }
        long epochDay = toEpochDay(year, month, day);
        long epochSecond = epochDay * 86_400L + hour * 3_600L + minute * 60L + second;
        return Instant.ofEpochSecond(epochSecond, nanos);
    }

    private static int parseDigits(String value, int offset, int count) {
        int result = 0;
        for (int i = 0; i < count; i++) {
            char c = value.charAt(offset + i);
            if (c < '0' || c > '9') {
                return -1;
            }
            result = result * 10 + (c - '0');
        }
        return result;
    }

    private static int maxDayOfMonth(int year, int month) {
        return switch (month) {
            case 2 -> isLeapYear(year) ? 29 : 28;
            case 4, 6, 9, 11 -> 30;
            default -> 31;
        };
    }

    private static boolean isLeapYear(int year) {
        return (year & 3) == 0 && (year % 100 != 0 || year % 400 == 0);
    }

    private static long toEpochDay(int year, int month, int day) {
        long y = year;
        long total = 365L * y;
        if (y >= 0) {
            total += (y + 3) / 4 - (y + 99) / 100 + (y + 399) / 400;
        } else {
            total -= y / -4 - y / -100 + y / -400;
        }
        total += (367L * month - 362L) / 12L;
        total += day - 1;
        if (month > 2) {
            total--;
            if (!isLeapYear(year)) {
                total--;
            }
        }
        return total - DAYS_0000_TO_1970;
    }

    private static Integer[] buildStatusCache() {
        Integer[] cache = new Integer[600];
        for (int i = 0; i < cache.length; i++) {
            cache[i] = i;
        }
        return cache;
    }
}
