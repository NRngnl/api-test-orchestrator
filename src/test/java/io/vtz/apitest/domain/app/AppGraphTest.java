package io.vtz.apitest.domain.app;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppGraphTest {
    @Test
    void startOrderPutsDependenciesFirstAndKeepsDeclarationOrderOtherwise() {
        List<AppSpec> specs = List.of(app("web", "api"), app("worker"), app("api", "db"), app("db"));

        List<String> order = AppGraph.startOrder(specs).stream().map(AppSpec::name).toList();

        assertEquals(List.of("db", "api", "web", "worker"), order);
    }

    @Test
    void rejectsDependencyOnUnknownApp() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AppGraph.startOrder(List.of(app("orders", "biling"))));

        assertEquals("App 'orders' depends on unknown app 'biling'", error.getMessage());
    }

    @Test
    void rejectsCycleAndNamesItsMembers() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AppGraph.startOrder(List.of(app("entry", "a"), app("a", "b"), app("b", "c"), app("c", "a"))));

        assertEquals("Dependency cycle between apps: a -> b -> c -> a", error.getMessage());
    }

    @Test
    void rejectsAppThatDependsOnItself() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AppGraph.startOrder(List.of(app("loop", "loop"))));

        assertEquals("Dependency cycle between apps: loop -> loop", error.getMessage());
    }

    @Test
    void rejectsDuplicateNames() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AppGraph.startOrder(List.of(app("orders"), app("orders"))));

        assertTrue(error.getMessage().contains("orders"));
    }

    @Test
    void dependentsListsAppsThatNameTheDependency() {
        List<AppSpec> specs = List.of(app("db"), app("api", "db"), app("worker", "db"), app("web", "api"));

        assertEquals(List.of("api", "worker"), AppGraph.dependents("db", specs));
    }

    static AppSpec app(String name, String... dependsOn) {
        URI url = URI.create("http://127.0.0.1:1/");
        return new AppSpec(name, List.of(name), null, null, Map.of(), Map.of(), Map.of(), url,
                new HealthCheck(HealthCheck.Kind.HTTP, url, Duration.ofSeconds(1), Duration.ofMillis(10)),
                null, List.of(dependsOn));
    }
}
