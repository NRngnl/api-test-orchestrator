package io.vtz.apitest.application.usecase;

import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.application.service.AppStartException;
import io.vtz.apitest.application.service.FakeApps;
import io.vtz.apitest.domain.app.AppCrash;
import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.vtz.apitest.application.service.FakeApps.app;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunKarateSuiteTest {
    private static final TestRunRequest REQUEST = new TestRunRequest(
            null, null, null, null, null, 1, false, false, false, false, null, null);

    private final FakeApps fake = new FakeApps();

    @Test
    void startsAppsBeforeKarateAndStopsThemAfter() {
        KarateRunnerPort karate = request -> {
            fake.log.add("karate");
            return result(0);
        };

        SuiteOutcome outcome = new RunKarateSuite(karate, fake.launcher()).run(REQUEST, List.of(app("orders")));

        assertTrue(outcome.passed());
        assertTrue(fake.indexOf("ready:orders") < fake.indexOf("karate"));
        assertTrue(fake.indexOf("karate") < fake.indexOf("stop:orders"));
    }

    @Test
    void appCrashDuringTheRunFailsTheOutcomeEvenWhenKaratePassed() {
        KarateRunnerPort karate = request -> {
            fake.exited.put("billing", 9);
            return result(0);
        };

        SuiteOutcome outcome = new RunKarateSuite(karate, fake.launcher())
                .run(REQUEST, List.of(app("orders"), app("billing")));

        assertTrue(outcome.result().passed());
        assertFalse(outcome.passed());
        assertEquals(List.of(new AppCrash("billing", 9)), outcome.crashes());
    }

    @Test
    void failedScenariosFailTheOutcome() {
        SuiteOutcome outcome = new RunKarateSuite(request -> result(1), fake.launcher()).run(REQUEST, List.of(app("orders")));

        assertFalse(outcome.passed());
        assertEquals(List.of(), outcome.crashes());
    }

    @Test
    void karateDoesNotRunWhenAnAppFailsToStart() {
        AtomicInteger runs = new AtomicInteger();
        fake.healthy = name -> false;
        fake.exited.put("orders", 2);

        assertThrows(AppStartException.class, () -> new RunKarateSuite(request -> {
            runs.incrementAndGet();
            return result(0);
        }, fake.launcher()).run(REQUEST, List.of(app("orders"))));

        assertEquals(0, runs.get());
    }

    @Test
    void appsAreStoppedWhenKarateThrows() {
        KarateRunnerPort karate = request -> {
            throw new IllegalStateException("engine broke");
        };

        assertThrows(IllegalStateException.class,
                () -> new RunKarateSuite(karate, fake.launcher()).run(REQUEST, List.of(app("orders"))));

        assertTrue(fake.log.contains("stop:orders"));
    }

    @Test
    void runsKarateAloneWithoutApps() {
        SuiteOutcome outcome = new RunKarateSuite(request -> result(0), fake.launcher()).run(REQUEST, List.of());

        assertTrue(outcome.passed());
        assertEquals(List.of(), fake.log);
    }

    @Test
    void shutdownDuringTheRunStopsEachAppOnce() {
        KarateRunnerPort karate = request -> {
            fake.shutdownActions.getFirst().run();
            return result(0);
        };

        new RunKarateSuite(karate, fake.launcher()).run(REQUEST, List.of(app("orders")));

        assertEquals(1, fake.log.stream().filter("stop:orders"::equals).count());
    }

    @Test
    void shutdownActionIsUnregisteredAfterANormalRun() {
        new RunKarateSuite(request -> result(0), fake.launcher()).run(REQUEST, List.of(app("orders")));

        assertEquals(List.of(), fake.shutdownActions);
        assertEquals(1, fake.log.stream().filter("stop:orders"::equals).count());
    }

    private static TestRunResult result(int failedScenarios) {
        return new TestRunResult(1, 0, 1, failedScenarios, Duration.ZERO, null, List.of(), List.of());
    }
}
