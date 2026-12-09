package io.vtz.apitest.infrastructure.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class ProcessTree {
    private static final long POLL_MILLIS = 20;

    private final Set<ProcessHandle> known = ConcurrentHashMap.newKeySet();

    ProcessTree(Process root) {
        known.add(root.toHandle());
    }

    void refresh() {
        List.copyOf(known).stream()
                .filter(ProcessHandle::isAlive)
                .flatMap(ProcessHandle::descendants)
                .forEach(known::add);
    }

    void terminate(Duration grace, Duration forcedWait) throws InterruptedException {
        refresh();
        List<ProcessHandle> tree = List.copyOf(known);
        tree.forEach(ProcessHandle::destroy);
        if (!awaitGone(tree, grace)) {
            tree.stream().filter(ProcessTree::isLive).forEach(ProcessHandle::destroyForcibly);
            awaitGone(tree, forcedWait);
        }
    }

    static boolean isLive(ProcessHandle handle) {
        return handle.isAlive() && !isZombie(handle.pid());
    }

    private static boolean awaitGone(List<ProcessHandle> tree, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (tree.stream().anyMatch(ProcessTree::isLive)) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            Thread.sleep(POLL_MILLIS);
        }
        return true;
    }

    private static boolean isZombie(long pid) {
        try {
            String stat = Files.readString(Path.of("/proc/" + pid + "/stat"));
            return stat.charAt(stat.lastIndexOf(')') + 2) == 'Z';
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
