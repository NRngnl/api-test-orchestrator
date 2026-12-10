package io.vtz.apitest.application.port;

public interface ShutdownPort {
    Runnable register(Runnable action);
}
