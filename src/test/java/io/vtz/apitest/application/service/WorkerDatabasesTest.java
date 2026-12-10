package io.vtz.apitest.application.service;

import io.vtz.apitest.application.port.WorkerDatabasePort;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.LogicalDatabase;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkerDatabasesTest {
    private static final List<LogicalDatabase> DATABASES = List.of(
            new LogicalDatabase("orders", List.of(Path.of("orders.sql"))),
            new LogicalDatabase("billing", List.of(Path.of("billing.sql"))));

    private final List<String> calls = new ArrayList<>();
    private final WorkerDatabasePort port = new WorkerDatabasePort() {
        @Override
        public void provision(LogicalDatabase database, DatabaseNames names) {
            calls.add("provision " + database.name() + " " + names.template(database.name()) + " " + names.physical(database.name()));
        }

        @Override
        public void drop(String workerName) {
            calls.add("drop " + workerName);
        }

        @Override
        public void close() {
            calls.add("close");
        }
    };

    @Test
    void prepareProvisionsEachLogicalDatabaseFromItsTemplateInConfigOrder() {
        workerDatabases(3).prepare();

        assertEquals(List.of(
                "provision orders orders_tpl orders_w3",
                "provision billing billing_tpl billing_w3"), calls);
    }

    @Test
    void prepareWithoutAWorkerProvisionsNothing() {
        assertThrows(IllegalStateException.class, () -> workerDatabases(null).prepare());

        assertEquals(List.of(), calls);
    }

    @Test
    void dropRemovesOnlyTheWorkersDatabasesAndNeverTheTemplatesOrLogicalOnes() {
        workerDatabases(3).drop();

        assertEquals(List.of("drop orders_w3", "drop billing_w3"), calls);
    }

    @Test
    void dropWithoutAWorkerDropsNothing() {
        assertThrows(IllegalStateException.class, () -> workerDatabases(null).drop());

        assertEquals(List.of(), calls);
    }

    @Test
    void closeReleasesThePort() {
        workerDatabases(3).close();

        assertEquals(List.of("close"), calls);
    }

    @Test
    void logicalDatabaseNeedsAtLeastOneSource() {
        assertThrows(IllegalArgumentException.class, () -> new LogicalDatabase("orders", List.of()));
    }

    private WorkerDatabases workerDatabases(Integer worker) {
        return new WorkerDatabases(port, new DatabaseNames(List.of("orders", "billing"), worker), DATABASES);
    }
}
