package io.vtz.apitest.infrastructure.karate;

import io.netty.channel.EventLoopGroup;
import io.vtz.apitest.application.port.MockServerPort;
import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.RunningMockServer;
import io.vtz.apitest.domain.mock.StopMode;

import java.net.BindException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

public class KarateMockServerRegistry implements MockServerPort {
    private static final int MAX_FIXED_PORT_BIND_ATTEMPTS = 3;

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
    public void reservePorts(Collection<Integer> fixedPorts) {
        reservations.reserveAll(fixedPorts);
    }

    @Override
    public RunningMockServer start(MockServerSpec spec) {
        if (spec.port() == 0) {
            NettyMockServer.PreparedHandler prepared = NettyMockServer.prepare(spec);
            long generation = stopAllGeneration;
            return bindAndRegister(spec, prepared, generation);
        }
        ReentrantLock portLock = portLockFor(spec.port());
        portLock.lock();
        try {
            reservations.reserve(spec.port());
            NettyMockServer.PreparedHandler prepared = NettyMockServer.prepare(spec);
            List<Entry> superseded;
            long generation;
            NettyMockServer.LockedHandler swappedOut = null;
            RunningMockServer hotSwapped = null;
            synchronized (this) {
                Entry existing = findEntryOnPort(spec.port());
                if (existing != null && !existing.fixedPort()) {
                    prepared.handler().releaseHttpClientsIfIdle();
                    throw new IllegalStateException(
                            "mock server port " + spec.port() + " is held by a running dynamic-port mock");
                }
                if (existing != null && existing.server().transportKey().equals(prepared.transportKey())) {
                    swappedOut = existing.server().swapHandler(prepared.handler());
                    servers.remove(existing.running().id());
                    hotSwapped = new RunningMockServer(
                            UUID.randomUUID().toString(),
                            spec.feature(),
                            existing.server().port(),
                            existing.server().isSsl(),
                            existing.server().url());
                    servers.put(hotSwapped.id(), new Entry(existing.server(), hotSwapped, spec.stopMode(), true));
                    superseded = List.of();
                    generation = stopAllGeneration;
                } else {
                    superseded = removeServersOnFixedPort(spec.port());
                    generation = stopAllGeneration;
                }
            }
            if (hotSwapped != null) {
                swappedOut.releaseHttpClientsIfIdle();
                return hotSwapped;
            }
            boolean supersededExisting = !superseded.isEmpty();
            if (supersededExisting) {
                stopEntries(superseded);
            }
            if (supersededExisting || ports.isClosing(spec.port())) {
                ports.awaitBindable(spec.port(), () -> stopAllGeneration != generation);
                reservations.reserve(spec.port());
            }
            return bindAndRegister(spec, prepared, generation);
        } finally {
            portLock.unlock();
        }
    }

    private RunningMockServer bindAndRegister(
            MockServerSpec spec, NettyMockServer.PreparedHandler prepared, long generation) {
        int maxAttempts = spec.port() == 0 ? 1 : MAX_FIXED_PORT_BIND_ATTEMPTS;
        NettyMockServer server = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (stopAllGeneration != generation) {
                prepared.handler().releaseHttpClientsIfIdle();
                throw new IllegalStateException(
                        "mock server start on port " + spec.port() + " aborted by a concurrent stopAll");
            }
            try {
                server = NettyMockServer.bind(spec.port(), prepared);
                break;
            } catch (Exception e) {
                if (isAddressInUse(e)) {
                    if (attempt < maxAttempts) {
                        try {
                            ports.awaitBindable(spec.port(), () -> stopAllGeneration != generation);
                            reservations.reserve(spec.port());
                            continue;
                        } catch (RuntimeException waitError) {
                            prepared.handler().releaseHttpClientsIfIdle();
                            throw waitError;
                        }
                    }
                    prepared.handler().releaseHttpClientsIfIdle();
                    throw new IllegalStateException(
                            "mock server port " + spec.port() + " was taken between the free-probe and the bind", e);
                }
                prepared.handler().releaseHttpClientsIfIdle();
                throw e instanceof RuntimeException runtimeException
                        ? runtimeException
                        : new IllegalStateException("failed to start mock server on port " + spec.port(), e);
            }
        }
        RunningMockServer running = new RunningMockServer(
                UUID.randomUUID().toString(), spec.feature(), server.port(), server.isSsl(), server.url());
        Entry entry = new Entry(server, running, spec.stopMode(), spec.port() != 0);
        boolean aborted;
        synchronized (this) {
            aborted = stopAllGeneration != generation;
            if (!aborted) {
                servers.put(running.id(), entry);
            }
        }
        if (aborted) {
            server.stop(StopMode.FAST);
            throw new IllegalStateException(
                    "mock server start on port " + spec.port() + " aborted by a concurrent stopAll");
        }
        return running;
    }

    @Override
    public void stop(String id) {
        Entry lookup;
        synchronized (this) {
            lookup = servers.get(id);
            if (lookup == null) {
                return;
            }
            if (!lookup.fixedPort()) {
                servers.remove(id);
                ports.markClosing(lookup.running().port());
            }
        }
        if (!lookup.fixedPort()) {
            stopEntries(List.of(lookup));
            return;
        }
        int port = lookup.running().port();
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
        NettyMockServer server = serverOnPort(port);
        if (server != null) {
            server.setVariable(key, value);
        }
    }

    @Override
    public Object getVariable(int port, String key) {
        NettyMockServer server = serverOnPort(port);
        return server == null ? null : server.getVariable(key);
    }

    EventLoopGroup workerGroup() {
        return NettyMockServer.sharedWorkerGroup();
    }

    void closeReservations() {
        reservations.close();
    }

    int portLockCount() {
        return portLocks.size();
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
            entry.server().stop(entry.stopMode());
            if (entry.fixedPort()) {
                reservations.reserve(port);
                if (entry.stopMode() == StopMode.FAST) {
                    ports.awaitListenerGone(port);
                }
            }
        } finally {
            ports.unmarkClosing(port);
        }
    }

    synchronized NettyMockServer serverOnPort(int port) {
        Entry entry = findEntryOnPort(port);
        return entry == null ? null : entry.server();
    }

    private Entry findEntryOnPort(int port) {
        for (Entry entry : servers.values()) {
            if (entry.running().port() == port) {
                return entry;
            }
        }
        return null;
    }

    private ReentrantLock portLockFor(int port) {
        return portLocks.computeIfAbsent(port, key -> new ReentrantLock());
    }

    private List<Entry> removeServersOnFixedPort(int port) {
        List<Entry> removed = new ArrayList<>();
        for (Entry entry : List.copyOf(servers.values())) {
            if (entry.fixedPort() && entry.running().port() == port) {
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

    private record Entry(NettyMockServer server, RunningMockServer running, StopMode stopMode, boolean fixedPort) {
    }
}
