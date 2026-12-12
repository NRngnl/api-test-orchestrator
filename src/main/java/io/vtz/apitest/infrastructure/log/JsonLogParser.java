package io.vtz.apitest.infrastructure.log;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.log.LogLevel;

import java.io.IOException;
import java.time.Instant;

public class JsonLogParser {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public LogEvent parse(String line) {
        if (line == null || firstNonWhitespace(line) != '{') {
            return unstructured(line);
        }
        try (JsonParser parser = OBJECT_MAPPER.getFactory().createParser(line)) {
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
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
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
            return new LogEvent(
                    parseInstant(time),
                    LogLevel.parse(level),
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
        return token.isNumeric() ? parser.getIntValue() : parser.getValueAsInt(0);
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
        try {
            return Instant.parse(value);
        } catch (Exception ignored) {
            return Instant.now();
        }
    }
}
