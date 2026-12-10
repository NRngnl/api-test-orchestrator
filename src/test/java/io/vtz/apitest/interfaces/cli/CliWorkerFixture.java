package io.vtz.apitest.interfaces.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.vtz.apitest.application.port.KarateRunnerPort;
import io.vtz.apitest.application.port.WorkerDatabasePort;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.domain.db.LogicalDatabase;
import io.vtz.apitest.domain.test.TestRunResult;
import io.vtz.apitest.infrastructure.process.ApiProcessSupervisor;
import io.vtz.apitest.testsupport.StubHttpApp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

@Timeout(value = 120, unit = TimeUnit.SECONDS)
abstract class CliWorkerFixture {
    static final String CONFIG_PROPERTY = "ato.config";
    static final String WORKER_PROPERTY = "ato.worker";
    static final TestRunResult PASSED = new TestRunResult(1, 0, 1, 0, Duration.ZERO, null, List.of(), List.of());
    static final String DATABASES = """
            mysql:
              jdbcUrl: jdbc:mysql://db.example:3306/
              username: setup
            databases:
              orders:
                initSql: [orders.sql]
              billing:
                initSql: [billing.sql]
            """;

    @TempDir
    Path directory;

    final List<String> calls = new CopyOnWriteArrayList<>();
    final List<DatabaseTarget> targets = new CopyOnWriteArrayList<>();
    final List<DatabaseTarget> replicas = new CopyOnWriteArrayList<>();
    volatile boolean closed;
    private String savedConfigProperty;
    private String savedWorkerProperty;
    private PrintStream savedOut;
    private PrintStream savedErr;
    private ByteArrayOutputStream out;
    private ByteArrayOutputStream err;

    @BeforeEach
    void captureProcessState() {
        savedConfigProperty = System.getProperty(CONFIG_PROPERTY);
        savedWorkerProperty = System.getProperty(WORKER_PROPERTY);
        savedOut = System.out;
        savedErr = System.err;
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreProcessState() {
        System.setOut(savedOut);
        System.setErr(savedErr);
        restore(CONFIG_PROPERTY, savedConfigProperty);
        restore(WORKER_PROPERTY, savedWorkerProperty);
    }

    ApiTestOrchestratorCli cli(String config, Integer worker) throws IOException {
        ApiTestOrchestratorCli cli = new ApiTestOrchestratorCli();
        cli.configPath = Files.writeString(directory.resolve("ato.yml"), config);
        cli.paths = List.of(directory.toString());
        cli.noColor = true;
        cli.worker = worker;
        cli.processes = ApiProcessSupervisor::new;
        cli.workerDatabasePorts = (target, replica) -> {
            targets.add(target);
            replicas.add(replica);
            return new RecordingPort();
        };
        return cli;
    }

    String appWithReplicaKeys() throws IOException {
        int port = StubHttpApp.freePort();
        List<String> command = StubHttpApp.shellThenServe(
                "echo db=$ORDERS_DB replica_db=$ORDERS_REPLICA_DB replica_host=$ORDERS_REPLICA_HOST", port, directory);
        return """
                apps:
                  orders:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthIntervalMillis: 50
                    environment: { ORDERS_HOST: "primary:3306", ORDERS_REPLICA_HOST: "replica:3306" }
                    dbEnv: { ORDERS_DB: orders, ORDERS_REPLICA_DB: orders }
                    replicaEnv: { ORDERS_REPLICA_HOST: ORDERS_HOST }
                """.formatted(new ObjectMapper().writeValueAsString(command), port);
    }

    String appWithoutDbEnv() throws IOException {
        int port = StubHttpApp.freePort();
        return """
                apps:
                  plain:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthIntervalMillis: 50
                """.formatted(new ObjectMapper().writeValueAsString(StubHttpApp.serve(port, directory)), port);
    }

    KarateRunnerPort karateRecorder() {
        return request -> {
            calls.add("karate");
            return PASSED;
        };
    }

    String out() {
        return out.toString(StandardCharsets.UTF_8);
    }

    String err() {
        return err.toString(StandardCharsets.UTF_8);
    }

    private static void restore(String property, String value) {
        if (value == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, value);
        }
    }

    class RecordingPort implements WorkerDatabasePort {
        @Override
        public void provision(LogicalDatabase database, DatabaseNames names) {
            calls.add("provision " + database.name() + " " + names.template(database.name()) + " " + names.physical(database.name()));
        }

        @Override
        public void awaitReplica() {
        }

        @Override
        public void drop(String workerName) {
            calls.add("drop " + workerName);
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
