package io.vtz.apitest.domain.app;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AppGraph {
    private AppGraph() {
    }

    public static List<AppSpec> startOrder(Collection<AppSpec> specs) {
        Map<String, AppSpec> byName = new LinkedHashMap<>();
        for (AppSpec spec : specs) {
            if (byName.put(spec.name(), spec) != null) {
                throw new IllegalArgumentException("Duplicate app name: " + spec.name());
            }
        }
        for (AppSpec spec : specs) {
            for (String dependency : spec.dependsOn()) {
                if (!byName.containsKey(dependency)) {
                    throw new IllegalArgumentException(
                            "App '" + spec.name() + "' depends on unknown app '" + dependency + "'");
                }
            }
        }
        List<AppSpec> order = new ArrayList<>();
        Set<String> done = new HashSet<>();
        for (AppSpec spec : specs) {
            visit(spec, byName, done, new ArrayDeque<>(), order);
        }
        return List.copyOf(order);
    }

    public static List<String> dependents(String name, Collection<AppSpec> specs) {
        return specs.stream().filter(spec -> spec.dependsOn().contains(name)).map(AppSpec::name).toList();
    }

    private static void visit(AppSpec spec, Map<String, AppSpec> byName, Set<String> done, Deque<String> path, List<AppSpec> order) {
        if (done.contains(spec.name())) {
            return;
        }
        if (path.contains(spec.name())) {
            List<String> cycle = new ArrayList<>(path.stream().dropWhile(name -> !name.equals(spec.name())).toList());
            cycle.add(spec.name());
            throw new IllegalArgumentException("Dependency cycle between apps: " + String.join(" -> ", cycle));
        }
        path.addLast(spec.name());
        for (String dependency : spec.dependsOn()) {
            visit(byName.get(dependency), byName, done, path, order);
        }
        path.removeLast();
        done.add(spec.name());
        order.add(spec);
    }
}
