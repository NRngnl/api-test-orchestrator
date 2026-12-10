package io.vtz.apitest.infrastructure.db;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

final class SqlSources {
    record SqlFile(String name, byte[] bytes) {
        String content() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private final List<SqlFile> files;

    private SqlSources(List<SqlFile> files) {
        this.files = files;
    }

    static SqlSources resolve(List<Path> entries) {
        List<SqlFile> files = new ArrayList<>();
        for (Path entry : entries) {
            if (Files.isDirectory(entry)) {
                List<Path> directoryFiles = sqlFilesIn(entry);
                if (directoryFiles.isEmpty()) {
                    throw new IllegalArgumentException("No .sql files in directory: " + entry);
                }
                directoryFiles.forEach(file -> files.add(read(file)));
            } else if (Files.isRegularFile(entry)) {
                files.add(read(entry));
            } else {
                throw new IllegalArgumentException("initSql path does not exist: " + entry);
            }
        }
        return new SqlSources(List.copyOf(files));
    }

    List<SqlFile> files() {
        return files;
    }

    String hash(List<String> logicalNames) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (SqlFile file : files) {
                digest.update(file.name().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(file.bytes());
                digest.update((byte) 0);
            }
            for (String name : logicalNames) {
                digest.update(name.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Path> sqlFilesIn(Path directory) {
        try (Stream<Path> children = Files.list(directory)) {
            return children
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".sql"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to list " + directory, e);
        }
    }

    private static SqlFile read(Path file) {
        try {
            return new SqlFile(file.getFileName().toString(), Files.readAllBytes(file));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + file, e);
        }
    }
}
