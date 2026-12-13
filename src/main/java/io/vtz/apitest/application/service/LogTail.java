package io.vtz.apitest.application.service;

import java.util.ArrayDeque;
import java.util.List;

final class LogTail {
    private static final int CAPACITY = 20;
    private static final int MAX_LINE_LENGTH = 500;

    private final ArrayDeque<String> lines = new ArrayDeque<>();

    synchronized void add(String line) {
        if (line == null) {
            return;
        }
        if (lines.size() == CAPACITY) {
            lines.removeFirst();
        }
        lines.addLast(line.length() > MAX_LINE_LENGTH ? line.substring(0, MAX_LINE_LENGTH) + "..." : line);
    }

    synchronized List<String> lines() {
        return List.copyOf(lines);
    }

    synchronized void clear() {
        lines.clear();
    }
}
