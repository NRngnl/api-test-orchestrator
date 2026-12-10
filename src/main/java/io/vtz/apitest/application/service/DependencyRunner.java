package io.vtz.apitest.application.service;

import io.vtz.apitest.domain.app.AppSpec;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

final class DependencyRunner {
    private DependencyRunner() {
    }

    static void run(List<AppSpec> processingOrder, Function<AppSpec, Collection<String>> prerequisites, Consumer<AppSpec> task) {
        Map<String, CompletableFuture<Void>> done = new HashMap<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (AppSpec app : processingOrder) {
                CompletableFuture<?>[] before = prerequisites.apply(app).stream()
                        .filter(done::containsKey)
                        .map(done::get)
                        .toArray(CompletableFuture[]::new);
                done.put(app.name(), CompletableFuture.allOf(before).thenRunAsync(() -> task.accept(app), executor));
            }
            CompletableFuture.allOf(done.values().toArray(CompletableFuture[]::new)).join();
        }
    }
}
