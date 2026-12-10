package io.vtz.apitest.domain.shard;

import java.io.File;
import java.nio.file.Path;

public final class FeatureKey {
    private FeatureKey() {
    }

    public static String of(Path file, Path workingDir) {
        Path root = workingDir.toAbsolutePath().normalize();
        Path absolute = root.resolve(file).normalize();
        Path key = absolute.startsWith(root) ? root.relativize(absolute) : absolute;
        return key.toString().replace(File.separatorChar, '/');
    }
}
