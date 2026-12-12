package io.vtz.apitest.domain.log;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

public final class LogFilterRule {
    private static final int UNSUPPORTED_LITERAL_FLAGS =
            Pattern.COMMENTS | Pattern.CANON_EQ | Pattern.UNICODE_CHARACTER_CLASS;

    private final LogLevel minimumLevel;
    private final List<Pattern> include;
    private final List<Pattern> exclude;
    private final CompiledRule[] includeRules;
    private final CompiledRule[] excludeRules;

    public LogFilterRule(LogLevel minimumLevel, List<Pattern> include, List<Pattern> exclude) {
        this.minimumLevel = minimumLevel == null ? LogLevel.ALL : minimumLevel;
        this.include = List.copyOf(include == null ? List.of() : include);
        this.exclude = List.copyOf(exclude == null ? List.of() : exclude);
        this.includeRules = compileAll(this.include);
        this.excludeRules = compileAll(this.exclude);
    }

    public LogLevel minimumLevel() {
        return minimumLevel;
    }

    public List<Pattern> include() {
        return include;
    }

    public List<Pattern> exclude() {
        return exclude;
    }

    public boolean includes(LogEvent event) {
        if (event == null || !minimumLevel.allows(event.level())) {
            return false;
        }
        if (includeRules.length == 0 && excludeRules.length == 0) {
            return true;
        }
        String searchable = null;
        for (CompiledRule rule : excludeRules) {
            if (rule.fieldMatchable) {
                if (rule.matchesFields(event)) {
                    return false;
                }
            } else {
                if (searchable == null) {
                    searchable = event.searchableText();
                }
                if (rule.matchesText(searchable)) {
                    return false;
                }
            }
        }
        if (includeRules.length == 0) {
            return true;
        }
        for (CompiledRule rule : includeRules) {
            if (rule.fieldMatchable) {
                if (rule.matchesFields(event)) {
                    return true;
                }
            } else {
                if (searchable == null) {
                    searchable = event.searchableText();
                }
                if (rule.matchesText(searchable)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof LogFilterRule that
                && minimumLevel == that.minimumLevel
                && include.equals(that.include)
                && exclude.equals(that.exclude);
    }

    @Override
    public int hashCode() {
        return Objects.hash(minimumLevel, include, exclude);
    }

    @Override
    public String toString() {
        return "LogFilterRule[minimumLevel=" + minimumLevel + ", include=" + include + ", exclude=" + exclude + "]";
    }

    private static CompiledRule[] compileAll(List<Pattern> patterns) {
        if (patterns.isEmpty()) {
            return CompiledRule.EMPTY_ARRAY;
        }
        CompiledRule[] rules = new CompiledRule[patterns.size()];
        for (int i = 0; i < patterns.size(); i++) {
            rules[i] = compileRule(patterns.get(i));
        }
        return rules;
    }

    private static CompiledRule compileRule(Pattern pattern) {
        int flags = pattern.flags();
        if ((flags & UNSUPPORTED_LITERAL_FLAGS) != 0) {
            return CompiledRule.regex(pattern);
        }
        boolean caseInsensitive = (flags & Pattern.CASE_INSENSITIVE) != 0;
        boolean unicodeCase = (flags & Pattern.UNICODE_CASE) != 0;
        String literal = pattern.pattern();
        if ((flags & Pattern.LITERAL) == 0) {
            if (literal.startsWith("(?i)")) {
                caseInsensitive = true;
                literal = literal.substring(4);
            }
            if (hasRegexMetacharacter(literal)) {
                return CompiledRule.regex(pattern);
            }
        }
        if (literal.isEmpty()) {
            return CompiledRule.MATCH_ALL;
        }
        if (caseInsensitive && (unicodeCase || !isAscii(literal))) {
            return CompiledRule.regex(pattern);
        }
        boolean fieldMatchable = literal.indexOf(' ') < 0;
        if (caseInsensitive) {
            return CompiledRule.ignoreCaseAscii(toLowerAsciiString(literal), fieldMatchable);
        }
        return CompiledRule.exactLiteral(literal, fieldMatchable);
    }

    private static boolean hasRegexMetacharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            switch (value.charAt(i)) {
                case '\\', '^', '$', '.', '|', '?', '*', '+', '(', ')', '[', ']', '{', '}' -> {
                    return true;
                }
                default -> {
                }
            }
        }
        return false;
    }

    private static boolean isAscii(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) >= 128) {
                return false;
            }
        }
        return true;
    }

    private static String toLowerAsciiString(String value) {
        char[] chars = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                if (chars == null) {
                    chars = value.toCharArray();
                }
                chars[i] = (char) (c + ('a' - 'A'));
            }
        }
        return chars == null ? value : new String(chars);
    }

    private static final class CompiledRule {
        private static final CompiledRule[] EMPTY_ARRAY = new CompiledRule[0];
        private static final CompiledRule MATCH_ALL = new CompiledRule(null, null, false, true, true);

        private final Pattern regex;
        private final String literal;
        private final boolean caseInsensitive;
        private final boolean matchAll;
        private final boolean fieldMatchable;

        private CompiledRule(
                Pattern regex,
                String literal,
                boolean caseInsensitive,
                boolean matchAll,
                boolean fieldMatchable) {
            this.regex = regex;
            this.literal = literal;
            this.caseInsensitive = caseInsensitive;
            this.matchAll = matchAll;
            this.fieldMatchable = fieldMatchable;
        }

        private static CompiledRule regex(Pattern pattern) {
            return new CompiledRule(pattern, null, false, false, false);
        }

        private static CompiledRule exactLiteral(String literal, boolean fieldMatchable) {
            return new CompiledRule(null, literal, false, false, fieldMatchable);
        }

        private static CompiledRule ignoreCaseAscii(String lowerLiteral, boolean fieldMatchable) {
            return new CompiledRule(null, lowerLiteral, true, false, fieldMatchable);
        }

        private boolean matchesFields(LogEvent event) {
            if (matchAll) {
                return true;
            }
            String message = event.message();
            if (matchesField(message)) {
                return true;
            }
            if (matchesField(event.uri())) {
                return true;
            }
            if (matchesField(event.method())) {
                return true;
            }
            if (matchesField(event.sql())) {
                return true;
            }
            if (matchesField(event.error())) {
                return true;
            }
            String raw = event.raw();
            return raw != null && raw != message && matchesText(raw);
        }

        private boolean matchesField(String value) {
            return value != null && !value.isEmpty() && matchesText(value);
        }

        private boolean matchesText(String text) {
            if (matchAll) {
                return true;
            }
            if (regex != null) {
                return regex.matcher(text).find();
            }
            if (!caseInsensitive) {
                return text.contains(literal);
            }
            return containsIgnoreCaseAscii(text, literal);
        }

        private static boolean containsIgnoreCaseAscii(String text, String lowerNeedle) {
            int needleLen = lowerNeedle.length();
            int limit = text.length() - needleLen;
            if (limit < 0) {
                return false;
            }
            char firstLower = lowerNeedle.charAt(0);
            for (int i = 0; i <= limit; i++) {
                if (toLowerAscii(text.charAt(i)) == firstLower && matchesAt(text, i, lowerNeedle, needleLen)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean matchesAt(String text, int offset, String lowerNeedle, int len) {
            for (int j = 1; j < len; j++) {
                if (toLowerAscii(text.charAt(offset + j)) != lowerNeedle.charAt(j)) {
                    return false;
                }
            }
            return true;
        }

        private static char toLowerAscii(char c) {
            return (c >= 'A' && c <= 'Z') ? (char) (c + ('a' - 'A')) : c;
        }
    }
}
