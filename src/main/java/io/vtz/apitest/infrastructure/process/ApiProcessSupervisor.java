package io.vtz.apitest.infrastructure.process;

import io.vtz.apitest.application.port.ApiProcessPort;
import io.vtz.apitest.domain.log.LogEvent;
import io.vtz.apitest.domain.process.ApiProcessSpec;
import io.vtz.apitest.infrastructure.log.JsonLogParser;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

public class ApiProcessSupervisor implements ApiProcessPort {
    private static final Duration GRACEFUL_STOP_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration FORCED_STOP_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration OUTPUT_DRAIN_TIMEOUT = Duration.ofSeconds(2);

    private static final JsonLogParser LOG_PARSER = new JsonLogParser();

    private final ReentrantLock lock = new ReentrantLock();
    private Process process;
    private ProcessTree tree;
    private AsyncSink<LogEvent> stdoutSink;
    private AsyncSink<String> stderrSink;
    private Thread stdoutReader;
    private Thread stderrReader;
    private Integer lastExitCode;

    @Override
    public void start(ApiProcessSpec spec, Consumer<LogEvent> stdout, Consumer<String> stderr) {
        lock.lock();
        try {
            if (process != null && !process.isAlive()) {
                process = null;
                closeSinks();
            }
            if (process != null) {
                throw new IllegalStateException("API process is already running");
            }
            Process started = null;
            AsyncSink<LogEvent> startedStdoutSink = null;
            AsyncSink<String> startedStderrSink = null;
            try {
                ProcessBuilder builder = new ProcessBuilder(spec.command());
                if (spec.workingDir() != null) {
                    builder.directory(spec.workingDir().toFile());
                }
                if (!spec.environment().isEmpty()) {
                    builder.environment().putAll(spec.environment());
                }
                started = builder.start();
                startedStdoutSink = stdout == null ? null : new AsyncSink<>("ato-api-stdout-log-consumer", stdout);
                startedStderrSink = stderr == null ? null : new AsyncSink<>("ato-api-stderr-log-consumer", stderr);
                process = started;
                tree = new ProcessTree(started);
                stdoutSink = startedStdoutSink;
                stderrSink = startedStderrSink;
                Process runningProcess = started;
                AsyncSink<LogEvent> runningStdoutSink = startedStdoutSink;
                AsyncSink<String> runningStderrSink = startedStderrSink;
                lastExitCode = null;
                stdoutReader = Thread.ofPlatform().daemon(true).name("ato-api-stdout-reader").start(() -> readStdout(runningProcess, runningStdoutSink));
                stderrReader = Thread.ofPlatform().daemon(true).name("ato-api-stderr-reader").start(() -> readStderr(runningProcess, runningStderrSink));
            } catch (Exception e) {
                cleanupFailedStart(started, startedStdoutSink, startedStderrSink);
                throw new IllegalStateException("Failed to start API process: " + spec.command(), e);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean awaitReady(ApiProcessSpec spec) {
        Instant deadline = Instant.now().plus(spec.healthTimeout());
        while (Instant.now().isBefore(deadline)) {
            if (Thread.currentThread().isInterrupted() || hasExited()) {
                return false;
            }
            if (HealthProbe.canConnect(spec.healthUrl())) {
                return true;
            }
            if (!sleep(spec.healthInterval())) {
                return false;
            }
        }
        return false;
    }

    @Override
    public int stop() {
        return stop(GRACEFUL_STOP_TIMEOUT);
    }

    @Override
    public int stop(Duration grace) {
        lock.lock();
        try {
            if (process == null) {
                return 0;
            }
            Process stopping = process;
            try {
                tree.terminate(grace, FORCED_STOP_TIMEOUT);
                return stopping.waitFor(FORCED_STOP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS) ? stopping.exitValue() : 1;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stopping.destroyForcibly();
                return 1;
            } finally {
                if (!stopping.isAlive()) {
                    lastExitCode = stopping.exitValue();
                    process = null;
                    tree = null;
                    joinReaders();
                    closeSinks();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public OptionalInt exitCode() {
        lock.lock();
        try {
            if (tree != null) {
                tree.refresh();
            }
            if (process != null && !process.isAlive()) {
                return OptionalInt.of(process.exitValue());
            }
            return process == null && lastExitCode != null ? OptionalInt.of(lastExitCode) : OptionalInt.empty();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean isRunning() {
        lock.lock();
        try {
            if (tree != null) {
                tree.refresh();
            }
            return process != null && process.isAlive();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        stop();
    }

    private boolean hasExited() {
        lock.lock();
        try {
            return process == null || !process.isAlive();
        } finally {
            lock.unlock();
        }
    }

    private void readStdout(Process runningProcess, AsyncSink<LogEvent> sink) {
        if (sink == null) {
            drainUnconsumed(runningProcess.getInputStream());
            return;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(runningProcess.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sink.accept(LOG_PARSER.parse(line));
            }
        } catch (Exception ignored) {
        } finally {
            sink.close();
        }
    }

    private void readStderr(Process runningProcess, AsyncSink<String> sink) {
        if (sink == null) {
            drainUnconsumed(runningProcess.getErrorStream());
            return;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(runningProcess.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sink.accept(line);
            }
        } catch (Exception ignored) {
        } finally {
            sink.close();
        }
    }

    private static void drainUnconsumed(InputStream stream) {
        try (stream) {
            stream.transferTo(OutputStream.nullOutputStream());
        } catch (Exception ignored) {
        }
    }

    private void joinReaders() {
        for (Thread reader : new Thread[]{stdoutReader, stderrReader}) {
            try {
                if (reader != null) {
                    reader.join(OUTPUT_DRAIN_TIMEOUT);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        stdoutReader = null;
        stderrReader = null;
    }

    private void closeSinks() {
        if (stdoutSink != null) {
            stdoutSink.close();
            stdoutSink = null;
        }
        if (stderrSink != null) {
            stderrSink.close();
            stderrSink = null;
        }
    }

    private void cleanupFailedStart(
            Process started,
            AsyncSink<LogEvent> startedStdoutSink,
            AsyncSink<String> startedStderrSink) {
        if (started != null && started.isAlive()) {
            started.destroyForcibly();
        }
        if (startedStdoutSink != null) {
            startedStdoutSink.close();
        }
        if (startedStderrSink != null) {
            startedStderrSink.close();
        }
        if (process == started) {
            process = null;
            tree = null;
            stdoutSink = null;
            stderrSink = null;
        }
    }

    private static boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
