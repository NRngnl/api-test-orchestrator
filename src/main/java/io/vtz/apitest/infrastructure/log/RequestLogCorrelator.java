package io.vtz.apitest.infrastructure.log;

import io.vtz.apitest.domain.log.LogEvent;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class RequestLogCorrelator {
    private static final int DEFAULT_MAX_REQUESTS = 128;
    static final int MAX_EVENTS_PER_REQUEST = 256;

    private final int maxRequests;
    private final Map<String, ArrayDeque<LogEvent>> byRequestId = new LinkedHashMap<>();
    private final Map<String, String> uriToRequestId = new LinkedHashMap<>();
    private String lastRequestId;

    public RequestLogCorrelator() {
        this(DEFAULT_MAX_REQUESTS);
    }

    public RequestLogCorrelator(int maxRequests) {
        if (maxRequests < 1) {
            throw new IllegalArgumentException("maxRequests must be at least 1");
        }
        this.maxRequests = maxRequests;
    }

    public synchronized void accept(LogEvent event) {
        if (event == null) {
            return;
        }
        event.requestIdOptional().ifPresent(requestId -> {
            ArrayDeque<LogEvent> events = byRequestId.get(requestId);
            if (events == null) {
                if (byRequestId.size() >= maxRequests) {
                    Iterator<String> oldest = byRequestId.keySet().iterator();
                    if (oldest.hasNext()) {
                        String evictedRequestId = oldest.next();
                        oldest.remove();
                        uriToRequestId.values().removeIf(evictedRequestId::equals);
                    }
                }
                events = new ArrayDeque<>(4);
                byRequestId.put(requestId, events);
            }
            if (events.size() == MAX_EVENTS_PER_REQUEST) {
                events.removeFirst();
            }
            events.addLast(event);
            lastRequestId = requestId;
            if ("REQUEST".equals(event.message()) && event.uri() != null) {
                uriToRequestId.put(event.uri(), requestId);
            }
        });
    }

    public synchronized Optional<List<LogEvent>> findByFailureUrl(String failureUrl) {
        String path = pathAndQuery(failureUrl);
        String requestId = uriToRequestId.get(path);
        if (requestId == null) {
            requestId = uriToRequestId.entrySet().stream()
                    .filter(entry -> entry.getKey().contains(path) || path.contains(entry.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
        }
        if (requestId == null) {
            return Optional.empty();
        }
        ArrayDeque<LogEvent> events = byRequestId.get(requestId);
        return Optional.of(events == null ? List.of() : List.copyOf(events));
    }

    public synchronized List<LogEvent> lastRequestLogs() {
        if (lastRequestId == null) {
            return List.of();
        }
        ArrayDeque<LogEvent> events = byRequestId.get(lastRequestId);
        return events == null ? List.of() : List.copyOf(events);
    }

    private static String pathAndQuery(String value) {
        try {
            URI uri = URI.create(value);
            return uri.getRawQuery() == null ? uri.getRawPath() : uri.getRawPath() + "?" + uri.getRawQuery();
        } catch (Exception ignored) {
            return value;
        }
    }
}
