package io.vtz.apitest.application.service;

import java.util.Optional;

public interface WorkQueue {
    Optional<ClaimedTask> claim();

    @FunctionalInterface
    interface ClaimedTask extends AutoCloseable {
        String path();

        default void complete() {
        }

        @Override
        default void close() {
        }
    }
}
