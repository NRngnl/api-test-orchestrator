package io.vtz.apitest.infrastructure.db;

import java.util.Locale;
import java.util.Set;

final class InitSqlGuard {
    private static final Set<String> DATABASE_KEYWORDS = Set.of("DATABASE", "SCHEMA");
    private static final Set<String> DATABASE_STATEMENTS = Set.of("CREATE", "DROP");
    private static final Set<String> SESSION_STATEMENTS = Set.of("SET", "LOCK", "BEGIN", "START", "PREPARE");

    record Inspection(String forbiddenStatement, boolean mayMutateSession) {
    }

    private InitSqlGuard() {
    }

    static String forbiddenStatement(String sql) {
        return inspect(sql).forbiddenStatement();
    }

    static Inspection inspect(String sql) {
        String[] first = {null};
        int[] headSize = {0};
        String[] forbidden = {null};
        boolean[] mutatesSession = {false};
        SqlScanner.scan(sql, (kind, start, end) -> {
            if (kind == SqlScanner.Kind.COMMENT) {
                if (end - start >= 3 && sql.startsWith("/*!", start)) {
                    mutatesSession[0] = true;
                }
                return true;
            }
            if (kind == SqlScanner.Kind.WHITESPACE) {
                return true;
            }
            if (kind == SqlScanner.Kind.OTHER && sql.charAt(start) == ';') {
                first[0] = null;
                headSize[0] = 0;
                return true;
            }
            if (headSize[0] == 0) {
                String word = kind == SqlScanner.Kind.WORD ? sql.substring(start, end).toUpperCase(Locale.ROOT) : "";
                first[0] = word;
                headSize[0] = 1;
                if (word.equals("USE") || word.equals("DELIMITER")) {
                    forbidden[0] = word;
                    return false;
                }
                if (SESSION_STATEMENTS.contains(word)) {
                    mutatesSession[0] = true;
                }
            } else if (headSize[0] == 1) {
                String second = kind == SqlScanner.Kind.WORD ? sql.substring(start, end).toUpperCase(Locale.ROOT) : "";
                headSize[0] = 2;
                if (DATABASE_STATEMENTS.contains(first[0]) && DATABASE_KEYWORDS.contains(second)) {
                    forbidden[0] = first[0] + " " + second;
                    return false;
                }
                if (first[0].equals("CREATE") && second.equals("TEMPORARY")) {
                    mutatesSession[0] = true;
                }
            }
            return true;
        });
        return new Inspection(forbidden[0], mutatesSession[0]);
    }
}
