package io.vtz.apitest.domain.mock;

import java.util.Locale;

public enum StopMode {
    FAST,
    WAIT;

    public static StopMode parse(String value) {
        if (value == null || value.isBlank()) {
            return FAST;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "fast" -> FAST;
            case "wait" -> WAIT;
            default -> throw new IllegalArgumentException(
                    "unknown mock stop mode '" + value + "', expected 'fast' or 'wait'");
        };
    }
}
