package io.vtz.apitest.infrastructure.process;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class AsyncSink<T> implements AutoCloseable {
    private static final Duration DRAIN_TIMEOUT = Duration.ofSeconds(2);
    private static final int QUEUE_CAPACITY = 8_192;
    private static final Object POISON = new Object();

    private final Consumer<T> consumer;
    private final BlockingQueue<Object> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CountDownLatch drained = new CountDownLatch(1);
    private final Thread worker;

    AsyncSink(String name, Consumer<T> consumer) {
        this.consumer = consumer;
        this.worker = consumer == null
                ? null
                : Thread.ofVirtual().name(name).start(this::drain);
        if (consumer == null) {
            drained.countDown();
        }
    }

    void accept(T item) {
        if (consumer != null && item != null && !closed.get()) {
            queue.offer(item);
        }
    }

    private void drain() {
        try {
            while (!closed.get() || !queue.isEmpty()) {
                Object item = queue.take();
                if (item == POISON) {
                    if (queue.isEmpty()) {
                        break;
                    }
                    continue;
                }
                try {
                    consumer.accept(cast(item));
                } catch (RuntimeException ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            drained.countDown();
        }
    }

    @SuppressWarnings("unchecked")
    private T cast(Object item) {
        return (T) item;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true) || worker == null) {
            return;
        }
        queue.offer(POISON);
        try {
            if (!drained.await(DRAIN_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                worker.interrupt();
            }
        } catch (InterruptedException e) {
            worker.interrupt();
            Thread.currentThread().interrupt();
        }
    }
}
