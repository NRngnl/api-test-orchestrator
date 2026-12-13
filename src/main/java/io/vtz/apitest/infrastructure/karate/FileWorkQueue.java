package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.application.service.WorkQueue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

public final class FileWorkQueue implements WorkQueue {
    private static final String INIT_LOCK = ".init.lock";
    private static final String INITIALIZED = ".initialized";
    private static final String TODO_SUFFIX = ".todo";
    private static final String RUNNING_SUFFIX = ".running";
    private static final String DONE_SUFFIX = ".done";
    private static final String FAILED_SUFFIX = ".failed";
    private static final int LOCK_STRIPES = 64;
    private static final ReentrantLock[] JVM_LOCKS = createLocks();

    @FunctionalInterface
    public interface FeatureListSupplier {
        List<String> get() throws IOException;
    }

    private final Path queueDir;
    private final String workerId;

    private FileWorkQueue(Path queueDir, String workerId) {
        this.queueDir = queueDir;
        this.workerId = workerId;
    }

    public static FileWorkQueue open(Path queueDir, String workerId, List<String> features) throws IOException {
        Objects.requireNonNull(features, "features");
        return open(queueDir, workerId, () -> features);
    }

    public static FileWorkQueue open(Path queueDir, String workerId, FeatureListSupplier featureList) throws IOException {
        Objects.requireNonNull(queueDir, "queueDir");
        Objects.requireNonNull(featureList, "featureList");
        Path dir = queueDir.toAbsolutePath().normalize();
        String sanitizedWorker = sanitizeWorkerId(workerId);
        Files.createDirectories(dir);
        initialize(dir, featureList);
        return new FileWorkQueue(dir, sanitizedWorker);
    }

    @Override
    public Optional<ClaimedTask> claim() {
        List<Path> candidates;
        try (Stream<Path> entries = Files.list(queueDir)) {
            candidates = entries
                    .filter(FileWorkQueue::isTodoName)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to list queue directory " + queueDir, e);
        }
        for (Path todo : candidates) {
            String todoName = todo.getFileName().toString();
            String id = todoName.substring(0, todoName.length() - TODO_SUFFIX.length());
            Path running = queueDir.resolve(id + ".w" + workerId + RUNNING_SUFFIX);
            try {
                Files.move(todo, running, StandardCopyOption.ATOMIC_MOVE);
            } catch (NoSuchFileException | FileAlreadyExistsException e) {
                continue;
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to claim task " + todo, e);
            }
            Path done = queueDir.resolve(id + ".w" + workerId + DONE_SUFFIX);
            Path failed = queueDir.resolve(id + ".w" + workerId + FAILED_SUFFIX);
            try {
                String featurePath = Files.readString(running, StandardCharsets.UTF_8).trim();
                return Optional.of(new FileClaimedTask(featurePath, running, done, failed));
            } catch (IOException e) {
                moveQuietly(running, failed);
                throw new UncheckedIOException("Failed to read claimed task " + running, e);
            }
        }
        return Optional.empty();
    }

    private static void initialize(Path dir, FeatureListSupplier featureList) throws IOException {
        Path lockFile = dir.resolve(INIT_LOCK);
        Path initialized = dir.resolve(INITIALIZED);
        ReentrantLock jvmLock = lockFor(lockFile);
        jvmLock.lock();
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock()) {
            if (Files.exists(initialized)) {
                return;
            }
            List<String> features = featureList.get();
            try (Stream<Path> existing = Files.list(dir)) {
                for (Path path : existing.filter(FileWorkQueue::isTodoName).toList()) {
                    Files.deleteIfExists(path);
                }
            }
            for (int i = 0; i < features.size(); i++) {
                String fileName = String.format(Locale.ROOT, "%06d%s", i + 1, TODO_SUFFIX);
                Files.writeString(dir.resolve(fileName), features.get(i), StandardCharsets.UTF_8);
            }
            Files.writeString(initialized, features.size() + "\n", StandardCharsets.UTF_8);
        } finally {
            jvmLock.unlock();
        }
    }

    private static boolean isTodoName(Path path) {
        return path.getFileName().toString().endsWith(TODO_SUFFIX);
    }

    private static String sanitizeWorkerId(String workerId) {
        String raw = workerId == null || workerId.isBlank()
                ? String.valueOf(ProcessHandle.current().pid())
                : workerId.trim();
        StringBuilder sanitized = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            sanitized.append(Character.isLetterOrDigit(ch) || ch == '-' || ch == '_' ? ch : '_');
        }
        return sanitized.isEmpty() ? String.valueOf(ProcessHandle.current().pid()) : sanitized.toString();
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void moveQuietly(Path source, Path target) {
        try {
            if (Files.exists(source)) {
                move(source, target);
            }
        } catch (IOException ignored) {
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

    private static final class FileClaimedTask implements ClaimedTask {
        private final String featurePath;
        private final Path running;
        private final Path done;
        private final Path failed;
        private final AtomicBoolean finished = new AtomicBoolean(false);

        private FileClaimedTask(String featurePath, Path running, Path done, Path failed) {
            this.featurePath = featurePath;
            this.running = running;
            this.done = done;
            this.failed = failed;
        }

        @Override
        public String path() {
            return featurePath;
        }

        @Override
        public void complete() {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            try {
                move(running, done);
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to mark task done " + running, e);
            }
        }

        @Override
        public void close() {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            moveQuietly(running, failed);
        }
    }
}
