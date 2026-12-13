package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.WorkerDatabasePort;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

public final class WorkerDatabases implements AutoCloseable {
    private static final int MAX_PARALLEL_PROVISION = 4;

    private final WorkerDatabasePort port;
    private final DatabaseNames names;
    private final List<LogicalDatabase> databases;

    public WorkerDatabases(WorkerDatabasePort port, DatabaseNames names, List<LogicalDatabase> databases) {
        this.port = port;
        this.names = names;
        this.databases = List.copyOf(databases);
    }

    public void prepare() {
        names.requireWorker();
        if (databases.isEmpty()) {
            return;
        }
        if (databases.size() == 1) {
            port.provision(databases.getFirst(), names);
        } else {
            provisionInParallel();
        }
        port.awaitReplica();
    }

    public void drop() {
        names.workerDatabases().forEach(port::drop);
    }

    @Override
    public void close() {
        port.close();
    }

    private void provisionInParallel() {
        List<List<Integer>> dependencies = crossDatabaseDependencies();
        Throwable firstFailure = null;
        boolean interrupted = false;
        try (ExecutorService executor = Executors.newFixedThreadPool(
                Math.min(databases.size(), MAX_PARALLEL_PROVISION),
                Thread.ofPlatform().daemon(true).name("ato-db-provision-", 1).factory())) {
            List<CompletableFuture<Void>> futures = new ArrayList<>(databases.size());
            for (int i = 0; i < databases.size(); i++) {
                LogicalDatabase database = databases.get(i);
                List<Integer> depIndices = dependencies.get(i);
                Runnable task = () -> port.provision(database, names);
                CompletableFuture<Void> future;
                if (depIndices.isEmpty()) {
                    future = CompletableFuture.runAsync(task, executor);
                } else {
                    CompletableFuture<?>[] prerequisites = depIndices.stream()
                            .map(futures::get)
                            .toArray(CompletableFuture[]::new);
                    future = CompletableFuture.allOf(prerequisites).thenRunAsync(task, executor);
                }
                futures.add(future);
            }
            for (CompletableFuture<Void> future : futures) {
                try {
                    future.get();
                } catch (InterruptedException e) {
                    interrupted = true;
                    if (firstFailure == null) {
                        firstFailure = new IllegalStateException("Interrupted while provisioning worker databases", e);
                    }
                    futures.forEach(item -> item.cancel(true));
                    executor.shutdownNow();
                    break;
                } catch (ExecutionException e) {
                    Throwable cause = unwrap(e.getCause());
                    if (firstFailure == null) {
                        firstFailure = cause;
                    } else if (cause != firstFailure) {
                        firstFailure.addSuppressed(cause);
                    }
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (firstFailure != null) {
            rethrow(firstFailure);
        }
    }

    private List<List<Integer>> crossDatabaseDependencies() {
        List<List<Integer>> dependencies = new ArrayList<>(databases.size());
        dependencies.add(List.of());
        for (int i = 1; i < databases.size(); i++) {
            List<String> sqlTexts = readExistingSqlFiles(databases.get(i).initSql());
            if (sqlTexts.isEmpty()) {
                dependencies.add(List.of());
                continue;
            }
            List<Integer> prereqs = new ArrayList<>();
            for (int earlier = 0; earlier < i; earlier++) {
                String earlierName = databases.get(earlier).name();
                if (referencesDatabase(sqlTexts, earlierName)) {
                    prereqs.add(earlier);
                }
            }
            dependencies.add(prereqs);
        }
        return dependencies;
    }

    private static List<String> readExistingSqlFiles(List<Path> entries) {
        List<String> contents = new ArrayList<>();
        for (Path entry : entries) {
            if (Files.isDirectory(entry)) {
                try (Stream<Path> children = Files.list(entry)) {
                    List<Path> files = children
                            .filter(Files::isRegularFile)
                            .filter(path -> path.getFileName().toString().endsWith(".sql"))
                            .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                            .toList();
                    for (Path file : files) {
                        contents.add(Files.readString(file, StandardCharsets.UTF_8));
                    }
                } catch (IOException ignored) {
                }
            } else if (Files.isRegularFile(entry)) {
                try {
                    contents.add(Files.readString(entry, StandardCharsets.UTF_8));
                } catch (IOException ignored) {
                }
            }
        }
        return contents;
    }

    private static boolean referencesDatabase(List<String> sqlTexts, String databaseName) {
        String quoted = "`" + databaseName + "`.";
        String unquoted = databaseName + ".";
        for (String sql : sqlTexts) {
            if (sql.contains(quoted) || containsUnquotedQualifier(sql, unquoted)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsUnquotedQualifier(String sql, String token) {
        int index = sql.indexOf(token);
        while (index >= 0) {
            if (index == 0 || !isIdentifierOrDot(sql.charAt(index - 1))) {
                return true;
            }
            index = sql.indexOf(token, index + 1);
        }
        return false;
    }

    private static boolean isIdentifierOrDot(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '.' || ch == '`';
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException(failure.getMessage(), failure);
    }
}
