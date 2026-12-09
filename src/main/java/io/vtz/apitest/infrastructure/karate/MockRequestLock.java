package io.vtz.apitest.infrastructure.karate;

import io.karatelabs.core.MockHandler;
import io.karatelabs.core.MockServer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

final class MockRequestLock {
    private static final Logger LOG = LoggerFactory.getLogger(MockRequestLock.class);
    private static final Field REQUEST_LOCK_FIELD = resolveRequestLockField();

    private MockRequestLock() {
    }

    static <T> T withLock(int port, MockServer server, Supplier<T> action) {
        ReentrantLock lock = lockOf(server);
        if (lock == null) {
            throw new IllegalStateException("cannot lock the Karate mock handler on port " + port
                    + ": Karate MockHandler.requestLock is unavailable (dependency skew?)");
        }
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    private static Field resolveRequestLockField() {
        try {
            Field field = MockHandler.class.getDeclaredField("requestLock");
            field.setAccessible(true);
            return field;
        } catch (RuntimeException | ReflectiveOperationException e) {
            LOG.warn("MockHandler.requestLock unavailable; mock starts without mockKeepAlive and mock variable access will fail fast", e);
            return null;
        }
    }

    private static ReentrantLock lockOf(MockServer server) {
        if (REQUEST_LOCK_FIELD == null) {
            return null;
        }
        try {
            return (ReentrantLock) REQUEST_LOCK_FIELD.get(server.getHandler());
        } catch (RuntimeException | ReflectiveOperationException e) {
            return null;
        }
    }
}
