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
        if (replacements.isEmpty()) {
            return sql;
        }
        StringBuilder result = new StringBuilder(sql.length());
        for (SqlScanner.Token token : SqlScanner.scan(sql)) {
            String name = token.identifier(sql);
            String replacement = name == null || !isQualifier(sql, token) ? null : replacements.get(name);
            if (replacement == null) {
                result.append(sql, token.start(), token.end());
            } else {
                result.append(token.kind() == SqlScanner.Kind.WORD ? replacement : Sql.quote(replacement));
            }
        }
        return result.toString();
    }

    static boolean mentionsAny(String sql, Collection<String> names) {
        return SqlScanner.scan(sql).stream().anyMatch(token -> {
            String name = token.identifier(sql);
            return name != null && names.contains(name);
        });
    }

    private static boolean isQualifier(String sql, SqlScanner.Token token) {
        boolean followedByDot = token.end() < sql.length() && sql.charAt(token.end()) == '.';
        boolean afterDot = token.start() > 0 && sql.charAt(token.start() - 1) == '.';
        return followedByDot && !afterDot;
    }
}
