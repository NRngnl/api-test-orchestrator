package io.vtz.apitest.application.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DotenvParserTest {
    @TempDir
    Path directory;

    @Test
    void parsesEntriesSkippingCommentsAndStrippingMatchingQuotes() throws Exception {
        Path envFile = Files.writeString(directory.resolve("sample.env"), """
                # comment line
                ENV=mock

                RECEIPT_MYSQL_PROTOCOL=tcp(mysql:3306)
                KARTE_TS_HOST="http://localhost:3000"
                SINGLE='single-quoted'
                WITH_EQUALS=a=b=c
                  SPACED_KEY = spaced value
                export EXPORTED=exported-value
                NO_SEPARATOR_LINE
                """);

        Map<String, String> values = new DotenvParser().parse(envFile);

        assertEquals("mock", values.get("ENV"));
        assertEquals("tcp(mysql:3306)", values.get("RECEIPT_MYSQL_PROTOCOL"));
        assertEquals("http://localhost:3000", values.get("KARTE_TS_HOST"));
        assertEquals("single-quoted", values.get("SINGLE"));
        assertEquals("a=b=c", values.get("WITH_EQUALS"));
        assertEquals("spaced value", values.get("SPACED_KEY"));
        assertEquals("exported-value", values.get("EXPORTED"));
        assertFalse(values.containsKey("NO_SEPARATOR_LINE"));
    }

    @Test
    void cachesUnmodifiableResultAcrossInstancesAndInvalidatesOnModification() throws Exception {
        Path envFile = Files.writeString(directory.resolve("cached.env"), "APP_MODE=v1\n");
        Files.setLastModifiedTime(envFile, FileTime.from(Instant.parse("2026-01-01T00:00:00Z")));

        Map<String, String> first = new DotenvParser().parse(envFile);
        Map<String, String> second = new DotenvParser().parse(directory.resolve("./cached.env"));

        assertSame(first, second);
        assertEquals("v1", first.get("APP_MODE"));
        assertThrows(UnsupportedOperationException.class, () -> first.put("NEW_KEY", "x"));

        Files.writeString(envFile, "APP_MODE=v2\n");
        Files.setLastModifiedTime(envFile, FileTime.from(Instant.parse("2026-01-01T00:00:01Z")));

        Map<String, String> updated = new DotenvParser().parse(envFile);
        assertEquals("v2", updated.get("APP_MODE"));
    }
}
