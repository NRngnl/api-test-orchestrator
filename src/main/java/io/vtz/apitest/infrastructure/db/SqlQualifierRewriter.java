package io.vtz.apitest.infrastructure.db;

import java.util.Collection;
import java.util.Map;

final class SqlQualifierRewriter {
    private SqlQualifierRewriter() {
    }

    static String replaceQualifier(String sql, String from, String to) {
        return replaceQualifiers(sql, Map.of(from, to));
    }

    static String replaceQualifiers(String sql, Map<String, String> replacements) {
        if (replacements.isEmpty() || sql.indexOf('.') < 0) {
            return sql;
        }
        StringBuilder[] result = {null};
        int[] copiedUpTo = {0};
        SqlScanner.scan(sql, (kind, start, end) -> {
            if ((kind == SqlScanner.Kind.WORD || kind == SqlScanner.Kind.QUOTED_IDENTIFIER)
                    && isQualifier(sql, start, end)) {
                String name = SqlScanner.identifier(sql, kind, start, end);
                String replacement = name == null ? null : replacements.get(name);
                if (replacement != null) {
                    if (result[0] == null) {
                        result[0] = new StringBuilder(sql.length() + 16);
                    }
                    result[0].append(sql, copiedUpTo[0], start);
                    result[0].append(kind == SqlScanner.Kind.WORD ? replacement : Sql.quote(replacement));
                    copiedUpTo[0] = end;
                }
            }
            return true;
        });
        if (result[0] == null) {
            return sql;
        }
        result[0].append(sql, copiedUpTo[0], sql.length());
        return result[0].toString();
    }

    static boolean mentionsAny(String sql, Collection<String> names) {
        if (names.isEmpty()) {
            return false;
        }
        boolean[] found = {false};
        SqlScanner.scan(sql, (kind, start, end) -> {
            if (kind == SqlScanner.Kind.WORD || kind == SqlScanner.Kind.QUOTED_IDENTIFIER) {
                String name = SqlScanner.identifier(sql, kind, start, end);
                if (name != null && names.contains(name)) {
                    found[0] = true;
                    return false;
                }
            }
            return true;
        });
        return found[0];
    }

    private static boolean isQualifier(String sql, int start, int end) {
        boolean followedByDot = end < sql.length() && sql.charAt(end) == '.';
        boolean afterDot = start > 0 && sql.charAt(start - 1) == '.';
        return followedByDot && !afterDot;
    }
}
