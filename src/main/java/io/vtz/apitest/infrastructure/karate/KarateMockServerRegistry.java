package io.vtz.apitest.infrastructure.karate;

import io.vtz.apitest.application.port.MockServerPort;
import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;
import io.karatelabs.core.MockServer;

import java.net.BindException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

public class KarateMockServerRegistry implements MockServerPort {
    private final Map<String, Entry> servers = new LinkedHashMap<>();
    private volatile long stopAllGeneration;
    private final ConcurrentMap<Integer, ReentrantLock> portLocks = new ConcurrentHashMap<>();
    private final MockPortGate ports;
    private final MockPortReservations reservations = new MockPortReservations();

    public KarateMockServerRegistry() {
        this(new MockPortGate());
    }

    KarateMockServerRegistry(MockPortGate ports) {
        this.ports = ports;
    }

    @Override
    public RunningMockServer start(MockServerSpec spec) {
        if (spec.port() == 0) {
            return bindAndRegister(spec, stopAllGeneration);
        }
        ReentrantLock portLock = portLockFor(spec.port());
        portLock.lock();
        try {
            reservations.reserve(spec.port());
            List<Entry> superseded;
            long generation;
            synchronized (this) {
                superseded = removeServersOnFixedPort(spec.port());
                generation = stopAllGeneration;
            }
            stopEntries(superseded);
            ports.awaitBindable(spec.port(), () -> stopAllGeneration != generation);
            return bindAndRegister(spec, generation);
        } finally {
            portLock.unlock();
        }
    }

    private RunningMockServer bindAndRegister(MockServerSpec spec, long generation) {
        Entry entry;
        synchronized (this) {
            if (stopAllGeneration != generation) {
                throw new IllegalStateException(
                        "mock server start on port " + spec.port() + " aborted by a concurrent stopAll");
            }
            MockServer server;
            try {
                server = buildServer(spec).start();
            } catch (Exception e) {
                if (isAddressInUse(e)) {
                    throw new IllegalStateException(
                            "mock server port " + spec.port() + " was taken between the free-probe and the bind", e);
                }
                throw e instanceof RuntimeException runtimeException
                        ? runtimeException
                        : new IllegalStateException("failed to start mock server on port " + spec.port(), e);
            }
            RunningMockServer running = new RunningMockServer(
                    UUID.randomUUID().toString(), spec.feature(), server.getPort(), server.isSsl(), server.getUrl());
            entry = new Entry(server, running, spec.stopMode(), spec.port() != 0);
            servers.put(running.id(), entry);
        }
        if (!spec.keepAlive()) {
            closeConnectionsAfterEachResponse(entry);
        }
        return entry.running();
    }

    private void closeConnectionsAfterEachResponse(Entry entry) {
        try {
            MockConnectionClose.apply(entry.running().port(), entry.server());
        } catch (RuntimeException e) {
            try {
                stop(entry.running().id());
            } catch (RuntimeException stopFailure) {
                e.addSuppressed(stopFailure);
            }
            throw e;
        }
    }

    @Override
    public void stop(String id) {
        Integer port = portOf(id);
        if (port == null) {
            return;
        }
        ReentrantLock portLock = portLockFor(port);
        portLock.lock();
        try {
            Entry entry;
            synchronized (this) {
                entry = servers.remove(id);
                if (entry != null) {
                    ports.markClosing(port);
                }
            }
            if (entry != null) {
                stopEntries(List.of(entry));
            }
        } finally {
            portLock.unlock();
        }
    }

    @Override
    public void stopAll() {
        List<Entry> toStop;
        synchronized (this) {
            stopAllGeneration++;
            toStop = new ArrayList<>(servers.values());
            toStop.forEach(entry -> ports.markClosing(entry.running().port()));
            servers.clear();
        }
        stopEntries(toStop);
    }

    @Override
    public synchronized List<RunningMockServer> runningServers() {
        return servers.values().stream().map(Entry::running).toList();
    }

    @Override
    public void setVariable(int port, String key, Object value) {
        MockServer server = serverOnPort(port);
        if (server != null) {
            MockRequestLock.withLock(port, server, () -> server.getHandler().getGlobals().put(key, value));
        }
    }

    @Override
    public Object getVariable(int port, String key) {
        MockServer server = serverOnPort(port);
        return server == null ? null : MockRequestLock.withLock(port, server, () -> server.getHandler().getVariable(key));
    }

    private void stopEntries(List<Entry> entries) {
        List<RuntimeException> errors = new ArrayList<>();
        for (Entry entry : entries) {
            try {
                stopListener(entry);
            } catch (RuntimeException e) {
                errors.add(e);
            }
        }
        if (errors.isEmpty()) {
            return;
        }
        IllegalStateException aggregate =
                new IllegalStateException("failed to stop " + errors.size() + " mock server(s); they were dropped from the registry");
        errors.forEach(aggregate::addSuppressed);
        throw aggregate;
    }

    private void stopListener(Entry entry) {
        int port = entry.running().port();
        try {
            MockWorkerShutdown.closeListenerThenQuietWorkers(entry.server());
            if (entry.stopMode() == StopMode.WAIT) {
                entry.server().stopAndWait();
            } else {
                entry.server().stopAsync();
                ports.awaitListenerGone(port);
            }
            if (entry.fixedPort()) {
                reservations.reserve(port);
            }
        } finally {
            ports.unmarkClosing(port);
        }
    }

    private synchronized Integer portOf(String id) {
        Entry entry = servers.get(id);
        return entry == null ? null : entry.running().port();
    }

    synchronized MockServer serverOnPort(int port) {
        return servers.values().stream()
                .filter(entry -> entry.running().port() == port)
                .findFirst()
                .map(Entry::server)
                .orElse(null);
    }

    private ReentrantLock portLockFor(int port) {
        return portLocks.computeIfAbsent(port, key -> new ReentrantLock());
    }

    private MockServer.Builder buildServer(MockServerSpec spec) {
        MockServer.Builder builder = MockServer.feature(spec.feature())
                .port(spec.port())
                .ssl(spec.ssl())
                .javaBridgeEnabled(spec.javaBridgeEnabled())
                .requestExpressionsEnabled(spec.requestExpressionsEnabled())
                .arg(spec.args());

        if (spec.pathPrefix() != null && !spec.pathPrefix().isBlank()) {
            builder.pathPrefix(spec.pathPrefix());
        }
        if (spec.certPath() != null && !spec.certPath().isBlank()) {
            builder.certPath(spec.certPath());
        }
        if (spec.keyPath() != null && !spec.keyPath().isBlank()) {
            builder.keyPath(spec.keyPath());
        }
        return builder;
    }

    private List<Entry> removeServersOnFixedPort(int port) {
        List<Entry> removed = new ArrayList<>();
        for (Entry entry : List.copyOf(servers.values())) {
            if (entry.running().port() == port) {
                servers.remove(entry.running().id());
                ports.markClosing(port);
                removed.add(entry);
            }
        }
        return removed;
    }

    private static boolean isAddressInUse(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof BindException) {
                return true;
            }
        }
        return false;
    }

    private record Entry(MockServer server, RunningMockServer running, StopMode stopMode, boolean fixedPort) {
    }
}
