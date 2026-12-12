package io.vtz.apitest.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class ParallelFalseTagScanner {
    private static final String IGNORED_TAG = "@parallel=false";
    private static final List<String> DOC_STRING_DELIMITERS = List.of("\"\"\"", "```");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");

    private ParallelFalseTagScanner() {
    }

    public static List<Integer> lineNumbers(String featureText) {
        if (featureText == null || !featureText.contains(IGNORED_TAG)) {
            return List.of();
        }
        List<Integer> lineNumbers = new ArrayList<>();
        String openDelimiter = null;
        int lineNumber = 0;
        for (String rawLine : LINE_BREAK.split(featureText, -1)) {
            lineNumber++;
            String line = rawLine.strip();
            if (openDelimiter != null) {
                if (line.startsWith(openDelimiter)) {
                    openDelimiter = null;
                }
            } else {
                openDelimiter = docStringOpener(line);
                if (openDelimiter == null && line.startsWith("@")) {
                    addOccurrences(line, lineNumber, lineNumbers);
                }
            }
        }
        return List.copyOf(lineNumbers);
    }

    private static String docStringOpener(String line) {
        for (String delimiter : DOC_STRING_DELIMITERS) {
            boolean atEdge = line.startsWith(delimiter) || line.endsWith(delimiter);
            if (atEdge && occurrences(line, delimiter) % 2 == 1) {
                return delimiter;
            }
        }
        return null;
    }

    private static void addOccurrences(String tagLine, int lineNumber, List<Integer> lineNumbers) {
        for (String token : WHITESPACE.split(tagLine)) {
            if (token.startsWith("#")) {
                return;
            }
            if (token.equals(IGNORED_TAG)) {
                lineNumbers.add(lineNumber);
            }
        }
    }

    private static int occurrences(String line, String delimiter) {
        return line.split(Pattern.quote(delimiter), -1).length - 1;
    }
}
