package io.vtz.apitest.infrastructure.karate;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.vtz.apitest.domain.shard.FeatureTimings;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

public final class TimingsFile {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ObjectWriter WRITER = MAPPER.writer(
            new DefaultPrettyPrinter().withObjectIndenter(new DefaultIndenter("  ", "\n")));
    private static final int LOCK_STRIPES = 64;
    private static final ReentrantLock[] JVM_LOCKS = createLocks();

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
        Path target = file.toAbsolutePath().normalize();
        Path parent = target.getParent();
        Files.createDirectories(parent);
        Path lockFile = parent.resolve(target.getFileName() + ".lock");
        ReentrantLock jvmLock = lockFor(lockFile);
        jvmLock.lock();
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock()) {
            FeatureTimings merged = read(target).merge(measured);
            String content = WRITER.writeValueAsString(merged.seconds()) + "\n";
            writeAtomically(parent, target, content);
        } finally {
            jvmLock.unlock();
        }
    }

    private static void writeAtomically(Path parent, Path target, String content) throws IOException {
        Path temp = Files.createTempFile(parent, target.getFileName() + ".", ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static ReentrantLock[] createLocks() {
        ReentrantLock[] locks = new ReentrantLock[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    private static ReentrantLock lockFor(Path lockFile) {
        return JVM_LOCKS[Math.floorMod(lockFile.hashCode(), LOCK_STRIPES)];
    }
}
