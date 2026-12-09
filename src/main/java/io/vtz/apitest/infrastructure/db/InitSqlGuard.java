package io.vtz.apitest.infrastructure.db;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class InitSqlGuard {
    private static final Set<String> DATABASE_KEYWORDS = Set.of("DATABASE", "SCHEMA");
    private static final Set<String> DATABASE_STATEMENTS = Set.of("CREATE", "DROP");

    private InitSqlGuard() {
    }

    static String forbiddenStatement(String sql) {
        List<String> head = new ArrayList<>();
        for (SqlScanner.Token token : SqlScanner.scan(sql)) {
            if (token.kind() == SqlScanner.Kind.COMMENT || token.kind() == SqlScanner.Kind.WHITESPACE) {
                continue;
            }
            if (token.kind() == SqlScanner.Kind.OTHER && sql.charAt(token.start()) == ';') {
                head.clear();
                continue;
            }
            if (head.size() < 2) {
                head.add(token.kind() == SqlScanner.Kind.WORD ? token.text(sql).toUpperCase(Locale.ROOT) : "");
                String found = forbidden(head);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static String forbidden(List<String> head) {
        String first = head.getFirst();
        if (first.equals("USE") || first.equals("DELIMITER")) {
            return first;
        }
        if (head.size() == 2 && DATABASE_STATEMENTS.contains(first) && DATABASE_KEYWORDS.contains(head.get(1))) {
            return first + " " + head.get(1);
        }
        return null;
    }
}
