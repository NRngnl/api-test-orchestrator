package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.domain.app.AppSpec;

import java.util.List;
import java.util.function.Supplier;

public class AppsFacade {
    private final Supplier<List<AppSpec>> specs;

    public AppsFacade(Supplier<List<AppSpec>> specs) {
        this.specs = specs;
    }

    public String url(String name) {
        return specs.get().stream()
                .filter(spec -> spec.name().equals(name))
                .findFirst()
                .map(spec -> spec.baseUrl().toString())
                .orElseThrow(() -> new IllegalArgumentException("App is not configured: " + name));
    }

    public List<String> names() {
        return specs.get().stream().map(AppSpec::name).toList();
    }
}
