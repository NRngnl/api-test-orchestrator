package io.vtz.apitest.application.service;

import io.vtz.apitest.domain.app.AppCrash;
import io.vtz.apitest.domain.app.AppSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static io.vtz.apitest.application.service.FakeApps.app;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class AppLauncherTest {
    private static final long BOUND_SECONDS = 30;
    private static final long MUTATION_WINDOW_SECONDS = 2;

    private final FakeApps fake = new FakeApps();

    @Test
    void appStartsOnlyAfterItsDependenciesAreHealthy() {
        CountDownLatch dependentStarted = new CountDownLatch(1);
        fake.onStart = name -> {
            if (!name.equals("db")) {
                dependentStarted.countDown();
            }
        };
        fake.healthy = name -> {
            if (name.equals("db")) {
                awaitQuietly(dependentStarted, MUTATION_WINDOW_SECONDS);
            }
            return true;
        };
        List<AppSpec> specs = List.of(app("web", "api"), app("api", "db"), app("db"));

        try (RunningApps running = fake.launcher().start(specs)) {
            assertTrue(fake.indexOf("healthy:db") < fake.indexOf("start:api"));
            assertTrue(fake.indexOf("healthy:api") < fake.indexOf("start:web"));
        }
    }

    @Test
    void appsWithoutPendingDependenciesStartInParallel() {
        CountDownLatch bothStarted = new CountDownLatch(2);
        fake.onStart = name -> bothStarted.countDown();
        fake.healthy = name -> bothStarted.getCount() == 0;

        try (RunningApps running = fake.launcher().start(List.of(app("orders"), app("billing")))) {
            assertTrue(fake.log.contains("ready:orders"));
            assertTrue(fake.log.contains("ready:billing"));
        }
    }

    @Test
    void appDoesNotWaitForUnrelatedSlowApps() {
        CountDownLatch dependentStarted = new CountDownLatch(1);
        fake.healthy = name -> !name.equals("slow") || dependentStarted.getCount() == 0;
        fake.onStart = name -> {
            if (name.equals("dependent")) {
                dependentStarted.countDown();
            }
        };

        try (RunningApps running = fake.launcher().start(List.of(app("slow"), app("fast"), app("dependent", "fast")))) {
            assertTrue(fake.log.contains("ready:slow"));
        }
    }

    @Test
    void stopsDependentsBeforeTheirDependenciesAndSiblingsTogether() {
        CountDownLatch siblingsStopping = new CountDownLatch(2);
        CountDownLatch siblingStopped = new CountDownLatch(1);
        fake.onStop = name -> {
            if (name.equals("top")) {
                awaitQuietly(siblingStopped, MUTATION_WINDOW_SECONDS);
            } else {
                if (!fake.log.contains("stopped:top")) {
                    fake.log.add("early:" + name);
                }
                siblingStopped.countDown();
                siblingsStopping.countDown();
                if (!awaitQuietly(siblingsStopping, BOUND_SECONDS)) {
                    fake.log.add("stalled:" + name);
                }
            }
        };
        RunningApps running = fake.launcher().start(List.of(app("left"), app("right"), app("top", "left", "right")));

        running.stop();

        assertTrue(fake.indexOf("stopped:top") < fake.indexOf("stop:left"));
        assertTrue(fake.indexOf("stopped:top") < fake.indexOf("stop:right"));
        assertNoEntryStartsWith("early:");
        assertNoEntryStartsWith("stalled:");
    }

    @Test
    void shutdownStopsAllAppsTogetherWithAShortGraceWhateverTheirStopGrace() {
        Duration longGrace = Duration.ofMinutes(5);
        CountDownLatch allStopping = new CountDownLatch(3);
        fake.onStop = name -> {
            allStopping.countDown();
            if (!awaitQuietly(allStopping, BOUND_SECONDS)) {
                fake.log.add("stalled:" + name);
            }
        };
        fake.launcher().start(List.of(
                FakeApps.appWithStopGrace("db", longGrace),
                FakeApps.appWithStopGrace("api", longGrace, "db"),
                FakeApps.appWithStopGrace("web", longGrace, "api")));

        fake.shutdownActions.getFirst().run();

        assertNoEntryStartsWith("stalled:");
        assertEquals(3, fake.graces.size());
        fake.graces.values().forEach(grace -> assertTrue(grace.compareTo(Duration.ofSeconds(10)) < 0, grace.toString()));
    }

    @Test
    void appThatExitsBeforeHealthyFailsFastWithNameCodeAndLastOutput() {
        fake.healthy = name -> false;
        fake.outputOnStart.put("billing", "listen failed");
        fake.exited.put("billing", 3);

        AppStartException error = assertThrows(AppStartException.class,
                () -> fake.launcher().start(List.of(app("orders"), app("billing"))));

        assertEquals("billing", error.app());
        assertTrue(error.getMessage().contains("exited with code 3"), error.getMessage());
        assertTrue(error.getMessage().contains("listen failed"), error.getMessage());
    }

    @Test
    void failureStopsEveryStartedAppAndNeverStartsDependents() {
        fake.healthy = name -> name.equals("db");
        fake.exited.put("api", 1);

        assertThrows(AppStartException.class,
                () -> fake.launcher().start(List.of(app("db"), app("api", "db"), app("web", "api"))));

        assertTrue(fake.log.contains("stop:db"));
        assertTrue(fake.log.contains("stop:api"));
        assertFalse(fake.log.contains("start:web"));
    }

    @Test
    void failureAbortsAppsThatAreStillWaitingForHealth() {
        fake.healthy = name -> false;
        fake.onStart = name -> {
            if (name.equals("waiting")) {
                fake.exited.put("broken", 2);
            }
        };
        AppSpec waiting = FakeApps.appWithHealthTimeout("waiting", Duration.ofMinutes(10));

        AppStartException error = assertTimeoutPreemptively(Duration.ofSeconds(BOUND_SECONDS),
                () -> assertThrows(AppStartException.class,
                        () -> fake.launcher().start(List.of(waiting, app("broken")))));

        assertEquals("broken", error.app());
        assertTrue(fake.log.contains("stop:waiting"));
    }

    @Test
    void appThatNeverBecomesHealthyFailsAtItsHealthTimeoutNamingTheUrl() {
        fake.healthy = name -> false;
        AppSpec slow = FakeApps.appWithHealthTimeout("slow", Duration.ofMillis(100));

        AppStartException error = assertThrows(AppStartException.class, () -> fake.launcher().start(List.of(slow)));

        assertEquals("failed to become ready: http://test/slow", error.getMessage());
        assertTrue(fake.log.contains("stop:slow"));
    }

    @Test
    void reportsAppsThatExitedWhileRunningAsCrashes() {
        try (RunningApps running = fake.launcher().start(List.of(app("orders"), app("billing")))) {
            fake.exited.put("billing", 137);

            assertEquals(List.of(new AppCrash("billing", 137)), running.crashes());
        }
    }

    @Test
    void appsStoppedByTheLauncherAreNotCrashes() {
        RunningApps running = fake.launcher().start(List.of(app("orders")));

        running.stop();

        assertEquals(List.of(), running.crashes());
    }

    @Test
    void stopIsIdempotent() {
        RunningApps running = fake.launcher().start(List.of(app("orders")));

        running.stop();
        running.close();

        assertEquals(1, fake.log.stream().filter("stop:orders"::equals).count());
    }

    @Test
    void appSetsStartedFromOneLauncherAreIndependent() {
        AppLauncher launcher = fake.launcher();
        RunningApps first = launcher.start(List.of(app("orders")));
        RunningApps second = launcher.start(List.of(app("orders")));

        first.stop();

        assertEquals(1, fake.log.stream().filter("stop:orders"::equals).count());
        second.stop();
        assertEquals(2, fake.log.stream().filter("stop:orders"::equals).count());
    }

    @Test
    void rejectsUnknownDependencyAndCycleBeforeStartingAnything() {
        assertThrows(IllegalArgumentException.class,
                () -> fake.launcher().start(List.of(app("orders"), app("billing", "missing"))));
        assertThrows(IllegalArgumentException.class,
                () -> fake.launcher().start(List.of(app("orders", "billing"), app("billing", "orders"))));

        assertEquals(List.of(), fake.log);
    }

    private void assertNoEntryStartsWith(String prefix) {
        assertFalse(fake.log.stream().anyMatch(entry -> entry.startsWith(prefix)), fake.log.toString());
    }

    private static boolean awaitQuietly(CountDownLatch latch, long seconds) {
        try {
            return latch.await(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
