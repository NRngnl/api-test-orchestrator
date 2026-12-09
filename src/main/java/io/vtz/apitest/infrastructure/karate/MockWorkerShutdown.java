package io.vtz.apitest.infrastructure.karate;

import io.karatelabs.core.MockServer;
import io.karatelabs.http.HttpServer;
import io.netty.channel.Channel;
import io.netty.channel.EventLoopGroup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;

final class MockWorkerShutdown {
    private static final Logger LOG = LoggerFactory.getLogger(MockWorkerShutdown.class);
    private static final long QUIET_PERIOD_MILLIS = 100;
    private static final long TIMEOUT_MILLIS = 15_000;
    private static final Accessors ACCESSORS = resolveAccessors();

    private MockWorkerShutdown() {
    }

    static void closeListenerThenQuietWorkers(MockServer server) {
        if (ACCESSORS == null) {
            return;
        }
        try {
            Object httpServer = ACCESSORS.httpServer().get(server);
            ((Channel) ACCESSORS.channel().get(httpServer)).close().awaitUninterruptibly(TIMEOUT_MILLIS);
            ((EventLoopGroup) ACCESSORS.workerGroup().get(httpServer))
                    .shutdownGracefully(QUIET_PERIOD_MILLIS, TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (RuntimeException | ReflectiveOperationException e) {
            LOG.warn("could not close the mock listener before its workers; a connection accepted during the stop can stay open", e);
        }
    }

    static EventLoopGroup workerGroupOf(MockServer server) {
        if (ACCESSORS == null) {
            return null;
        }
        try {
            return (EventLoopGroup) ACCESSORS.workerGroup().get(ACCESSORS.httpServer().get(server));
        } catch (RuntimeException | ReflectiveOperationException e) {
            return null;
        }
    }

    private static Accessors resolveAccessors() {
        try {
            Field httpServer = MockServer.class.getDeclaredField("httpServer");
            Field channel = HttpServer.class.getDeclaredField("channel");
            Field workerGroup = HttpServer.class.getDeclaredField("workerGroup");
            httpServer.setAccessible(true);
            channel.setAccessible(true);
            workerGroup.setAccessible(true);
            return new Accessors(httpServer, channel, workerGroup);
        } catch (RuntimeException | ReflectiveOperationException e) {
            LOG.warn("Karate HttpServer.channel or workerGroup unavailable; a connection accepted during a mock stop can stay open (dependency skew?)", e);
            return null;
        }
    }

    private record Accessors(Field httpServer, Field channel, Field workerGroup) {
    }
}
