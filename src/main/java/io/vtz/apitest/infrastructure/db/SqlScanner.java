package io.vtz.apitest.infrastructure.db;

import java.util.ArrayList;
import java.util.List;

final class SqlScanner {
    enum Kind { WORD, QUOTED_IDENTIFIER, STRING, COMMENT, WHITESPACE, OTHER }

    record Token(Kind kind, int start, int end) {
        String text(String sql) {
            return sql.substring(start, end);
        }

        String identifier(String sql) {
            if (kind == Kind.WORD) {
                return text(sql);
            }
            boolean closed = end - 1 > start && sql.charAt(end - 1) == '`';
            return kind == Kind.QUOTED_IDENTIFIER && closed
                    ? sql.substring(start + 1, end - 1).replace("``", "`")
                    : null;
        }
    }

    private SqlScanner() {
    }

    static List<Token> scan(String sql) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        while (i < sql.length()) {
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
            } else if (sql.startsWith("/*", i)) {
                int close = sql.indexOf("*/", i + 2);
                kind = Kind.COMMENT;
                end = close < 0 ? sql.length() : close + 2;
            } else if (isWordChar(c)) {
                kind = Kind.WORD;
                end = endOfWord(sql, i);
            } else {
                kind = Character.isWhitespace(c) ? Kind.WHITESPACE : Kind.OTHER;
                end = i + 1;
            }
            tokens.add(new Token(kind, i, end));
            i = end;
        }
        return tokens;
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
