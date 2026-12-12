package io.vtz.apitest.infrastructure.process;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class AsyncSink<T> implements AutoCloseable {
    private static final Duration DRAIN_TIMEOUT = Duration.ofSeconds(2);
    private static final int QUEUE_CAPACITY = 8_192;
    private static final int DRAIN_BATCH_SIZE = 256;
    private static final Object POISON = new Object();

    private final Consumer<T> consumer;
    private final BlockingQueue<Object> queue;
    private final AtomicBoolean closed;
    private final CountDownLatch drained;
    private final Thread worker;

    AsyncSink(String name, Consumer<T> consumer) {
        this.consumer = consumer;
        if (consumer == null) {
            this.queue = null;
            this.closed = null;
            this.drained = null;
            this.worker = null;
        } else {
            this.queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
            this.closed = new AtomicBoolean();
            this.drained = new CountDownLatch(1);
            this.worker = Thread.ofVirtual().name(name).start(this::drain);
        }
    }

    void accept(T item) {
        if (queue != null && item != null && !closed.get()) {
            queue.offer(item);
        }
    }

    private void drain() {
        List<Object> batch = new ArrayList<>(64);
        try {
            while (!closed.get() || !queue.isEmpty()) {
                Object first = queue.take();
                if (first != POISON) {
                    deliver(first);
                }
                int count = queue.drainTo(batch, DRAIN_BATCH_SIZE);
                for (int i = 0; i < count; i++) {
                    Object item = batch.get(i);
                    if (item != POISON) {
                        deliver(item);
                    }
                }
                batch.clear();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            drained.countDown();
        }
    }

    private void deliver(Object item) {
        try {
            consumer.accept(cast(item));
        } catch (RuntimeException ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private T cast(Object item) {
        return (T) item;
    }

    @Override
    public void close() {
        if (worker == null || !closed.compareAndSet(false, true)) {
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
