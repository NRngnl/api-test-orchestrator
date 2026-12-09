package io.vtz.apitest.domain.app;

import java.net.URI;
import java.time.Duration;

public record HealthCheck(Kind kind, URI url, Duration timeout, Duration interval) {
    private static final Duration MIN_WAIT = Duration.ofMillis(1);

    public enum Kind { TCP, HTTP }

    public HealthCheck {
        if (kind == null || url == null) {
            throw new IllegalArgumentException("health kind and url are required");
        }
        if (timeout == null || timeout.compareTo(MIN_WAIT) < 0) {
            throw new IllegalArgumentException("healthTimeout must be at least 1 millisecond");
        }
        if (interval == null || interval.compareTo(MIN_WAIT) < 0) {
            throw new IllegalArgumentException("healthInterval must be at least 1 millisecond");
        }
    }
}
