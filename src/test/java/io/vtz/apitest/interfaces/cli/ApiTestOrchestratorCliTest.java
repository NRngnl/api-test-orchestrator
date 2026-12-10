package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ApiTestOrchestratorCliTest {
    private static final String EVENT_LOOP_THREADS = "io.netty.eventLoopThreads";

    private String savedEventLoopThreads;

    @BeforeEach
    void saveEventLoopThreads() {
        savedEventLoopThreads = System.getProperty(EVENT_LOOP_THREADS);
        System.clearProperty(EVENT_LOOP_THREADS);
    }

    @AfterEach
    void restoreEventLoopThreads() {
        if (savedEventLoopThreads == null) {
            System.clearProperty(EVENT_LOOP_THREADS);
        } else {
            System.setProperty(EVENT_LOOP_THREADS, savedEventLoopThreads);
        }
    }

    @Test
    void nettyEventLoopThreadsDefaultToTwoWhenUnset() {
        ApiTestOrchestratorCli.capNettyEventLoopThreads();

        assertEquals("2", System.getProperty(EVENT_LOOP_THREADS));
    }

    @Test
    void presetNettyEventLoopThreadsAreKept() {
        System.setProperty(EVENT_LOOP_THREADS, "6");

        ApiTestOrchestratorCli.capNettyEventLoopThreads();

        assertEquals("6", System.getProperty(EVENT_LOOP_THREADS));
    }

    @Test
    void noColorOverrideDisablesConfiguredColors() {
        ApiTestOrchestratorCli cli = new ApiTestOrchestratorCli();
        cli.noColor = true;
        FrameworkConfig config = new FrameworkConfig();
        config.logging.colors = true;

        cli.applyOverrides(config);

        assertFalse(config.logging.colors);
    }
}
