package io.vtz.apitest.infrastructure.karate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class FeatureFileLocator {
    private static final String FEATURE_SUFFIX = ".feature";
    private static final String CLASSPATH_PREFIX = "classpath:";
    private static final Pattern LINE_SELECTOR = Pattern.compile("(?<=\\.feature):\\d+$");

    private FeatureFileLocator() {
    }

    public static List<Path> locate(List<String> paths) throws IOException {
        Set<Path> featureFiles = new LinkedHashSet<>();
        for (String entry : paths) {
            if (entry.startsWith(CLASSPATH_PREFIX)) {
                continue;
            }
            Path path = Path.of(LINE_SELECTOR.matcher(entry).replaceFirst("")).normalize();
            if (Files.isDirectory(path)) {
                try (Stream<Path> tree = Files.walk(path)) {
                    tree.filter(FeatureFileLocator::isFeatureFile).sorted().forEach(featureFiles::add);
                }
            } else if (isFeatureFile(path)) {
                featureFiles.add(path);
            }
        }
        return List.copyOf(featureFiles);
    }

    private static boolean isFeatureFile(Path path) {
        return path.toString().endsWith(FEATURE_SUFFIX) && Files.isRegularFile(path);
    }
}
