package io.vtz.apitest.interfaces.cli;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiTestOrchestratorCliDropTest extends CliWorkerFixture {
    @Test
    void dropRemovesOnlyThisWorkersDatabasesAndDoesNotRunKarate() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES, 3);
        cli.dropWorkerDatabases = true;
        cli.karateRunner = karateRecorder();

        int exitCode = cli.call();

        assertEquals(0, exitCode);
        assertEquals(List.of("drop orders_w3", "drop billing_w3"), calls);
    }

    @Test
    void dropWithoutWorkerFailsAndDropsNothing() throws IOException {
        ApiTestOrchestratorCli cli = cli(DATABASES, null);
        cli.dropWorkerDatabases = true;

        int exitCode = cli.call();

        assertEquals(1, exitCode);
        assertEquals(List.of(), calls);
        assertTrue(err().contains("[engine:error] A worker number is required"), err());
    }

    @Test
    void workerOptionsAreParsedAndANonNumericWorkerIsRejected() {
        ApiTestOrchestratorCli parsed = new ApiTestOrchestratorCli();
        new CommandLine(parsed).parseArgs("--worker", "4", "--drop-worker-databases");

        assertEquals(4, parsed.worker);
        assertTrue(parsed.dropWorkerDatabases);
        assertEquals(2, new CommandLine(new ApiTestOrchestratorCli()).execute("--worker", "four"));
    }
}
