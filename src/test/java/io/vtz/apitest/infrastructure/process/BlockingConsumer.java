package io.vtz.apitest.infrastructure.process;

import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

final class BlockingConsumer<T> implements Consumer<T>, AutoCloseable {
    private final CountDownLatch released = new CountDownLatch(1);

    @Override
    public void accept(T item) {
        try {
            released.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        released.countDown();
    }
}
