package io.vtz.apitest.infrastructure.process;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 15, unit = TimeUnit.SECONDS)
class AsyncSinkTest {
    @Test
    void closeWakesBlockedWorkerImmediately() throws InterruptedException {
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        AsyncSink<String> sink = new AsyncSink<>("test-sink", received::add);
        sink.accept("first");
        Thread.sleep(20);

        assertTimeoutPreemptively(Duration.ofMillis(50), sink::close);
        assertEquals(List.of("first"), received);
    }

    @Test
    void closeDrainsFullQueuePromptlyWithoutStalling() throws InterruptedException {
        int capacity = 8_192;
        CountDownLatch gate = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        List<Integer> received = Collections.synchronizedList(new ArrayList<>());
        AsyncSink<Integer> sink = new AsyncSink<>("full-sink", item -> {
            started.countDown();
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            received.add(item);
        });

        sink.accept(0);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        for (int i = 1; i <= capacity; i++) {
            sink.accept(i);
        }
        gate.countDown();

        assertTimeoutPreemptively(Duration.ofSeconds(1), sink::close);
        assertEquals(capacity + 1, received.size());
    }

    @Test
    void nullConsumerAcceptsAndClosesWithoutSpawningWorker() {
        AsyncSink<String> sink = new AsyncSink<>("noop-sink", null);
        sink.accept("ignored");
        assertTimeoutPreemptively(Duration.ofMillis(50), sink::close);
    }
}
