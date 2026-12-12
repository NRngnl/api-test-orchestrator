package io.vtz.apitest.infrastructure.db;

final class SqlScanner {
    enum Kind { WORD, QUOTED_IDENTIFIER, STRING, COMMENT, WHITESPACE, OTHER }

    @FunctionalInterface
    interface TokenConsumer {
        boolean accept(Kind kind, int start, int end);
    }

    private SqlScanner() {
    }

    static String identifier(String sql, Kind kind, int start, int end) {
        if (kind == Kind.WORD) {
            return sql.substring(start, end);
        }
        boolean closed = end - 1 > start && sql.charAt(end - 1) == '`';
        return kind == Kind.QUOTED_IDENTIFIER && closed
                ? sql.substring(start + 1, end - 1).replace("``", "`")
                : null;
    }

    static void scan(String sql, TokenConsumer consumer) {
        int length = sql.length();
        int i = 0;
        while (i < length) {
            char c = sql.charAt(i);
            Kind kind;
            int end;
            if (c == '\'' || c == '"') {
                kind = Kind.STRING;
                end = endOfString(sql, i, c);
            } else if (c == '`') {
                kind = Kind.QUOTED_IDENTIFIER;
                end = endOfQuotedIdentifier(sql, i);
            } else if (startsLineComment(sql, i)) {
                kind = Kind.COMMENT;
                end = endOfLine(sql, i);
            } else if (c == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
                int close = sql.indexOf("*/", i + 2);
                kind = Kind.COMMENT;
                end = close < 0 ? length : close + 2;
            } else if (isWordChar(c)) {
                kind = Kind.WORD;
                end = endOfWord(sql, i);
            } else if (Character.isWhitespace(c)) {
                kind = Kind.WHITESPACE;
                end = endOfWhitespace(sql, i);
            } else {
                kind = Kind.OTHER;
                end = i + 1;
            }
            if (!consumer.accept(kind, i, end)) {
                return;
            }
            i = end;
        }
    }

    private static int endOfWhitespace(String sql, int start) {
        int length = sql.length();
        int i = start + 1;
        while (i < length && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int endOfString(String sql, int start, char quote) {
        int i = start + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == quote) {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                    i += 2;
                } else {
                    return i + 1;
                }
            } else {
                i++;
            }
        }
        return sql.length();
    }

    private static int endOfQuotedIdentifier(String sql, int start) {
        int i = start + 1;
        while (i < sql.length()) {
            if (sql.charAt(i) == '`') {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == '`') {
                    i += 2;
                } else {
                    return i + 1;
                }
            } else {
                i++;
            }
        }
        return sql.length();
    }

    private static boolean startsLineComment(String sql, int i) {
        if (sql.charAt(i) == '#') {
            return true;
        }
        return sql.startsWith("--", i) && (i + 2 >= sql.length() || Character.isWhitespace(sql.charAt(i + 2)));
    }

    private static int endOfLine(String sql, int start) {
        int newline = sql.indexOf('\n', start);
        return newline < 0 ? sql.length() : newline + 1;
    }

    private static int endOfWord(String sql, int start) {
        int i = start;
        while (i < sql.length() && isWordChar(sql.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}
