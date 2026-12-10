package io.vtz.apitest.infrastructure.karate;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.vtz.apitest.domain.shard.FeatureTimings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class TimingsFile {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ObjectWriter WRITER = MAPPER.writer(
            new DefaultPrettyPrinter().withObjectIndenter(new DefaultIndenter("  ", "\n")));

    private TimingsFile() {
    }

    public static FeatureTimings read(Path file) throws IOException {
        if (!Files.exists(file)) {
            return FeatureTimings.empty();
        }
        Map<String, Double> seconds = MAPPER.readValue(file.toFile(), new TypeReference<>() {
        });
        return new FeatureTimings(seconds);
    }

    public static void merge(Path file, Map<String, Double> measured) throws IOException {
        FeatureTimings merged = read(file).merge(measured);
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Files.writeString(file, WRITER.writeValueAsString(merged.seconds()) + "\n");
    }
}
