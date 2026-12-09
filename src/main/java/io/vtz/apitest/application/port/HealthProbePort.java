package io.vtz.apitest.application.port;

import io.vtz.apitest.domain.app.HealthCheck;

public interface HealthProbePort {
    boolean isHealthy(HealthCheck check);
}
