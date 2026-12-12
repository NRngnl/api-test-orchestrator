package io.vtz.apitest.application.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public class DotenvParser {
    private static final int MAX_CACHE_ENTRIES = 256;
    private static final ConcurrentHashMap<CacheKey, Map<String, String>> CACHE = new ConcurrentHashMap<>();

    public Map<String, String> parse(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(normalized, BasicFileAttributes.class);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read env file: " + file, e);
        }
        FileTime modified = attributes.lastModifiedTime();
        CacheKey key = new CacheKey(
                normalized,
                modified.toMillis(),
                modified.to(TimeUnit.NANOSECONDS),
                attributes.size());
        Map<String, String> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Map<String, String> parsed = Collections.unmodifiableMap(parseUncached(file, normalized));
        if (CACHE.size() >= MAX_CACHE_ENTRIES) {
            CACHE.clear();
        }
        Map<String, String> existing = CACHE.putIfAbsent(key, parsed);
        return existing != null ? existing : parsed;
    }

    private static Map<String, String> parseUncached(Path originalFile, Path normalized) {
        Map<String, String> values = new LinkedHashMap<>();
        try (BufferedReader reader = Files.newBufferedReader(normalized, StandardCharsets.UTF_8)) {
            String rawLine;
            while ((rawLine = reader.readLine()) != null) {
                String line = rawLine.strip();
                if (line.isEmpty() || line.charAt(0) == '#') {
                    continue;
                }
                if (line.startsWith("export ")) {
                    line = line.substring("export ".length()).strip();
                }
                int separator = line.indexOf('=');
                if (separator <= 0) {
                    continue;
                }
                String key = line.substring(0, separator).strip();
                String value = stripSurroundingQuotes(line.substring(separator + 1).strip());
                values.put(key, value);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read env file: " + originalFile, e);
        }
        return values;
    }

    private static String stripSurroundingQuotes(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private record CacheKey(Path normalizedPath, long lastModifiedMillis, long lastModifiedNanos, long fileSize) {
    }
}
