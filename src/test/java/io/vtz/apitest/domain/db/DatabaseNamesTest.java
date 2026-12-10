package io.vtz.apitest.domain.db;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DatabaseNamesTest {
    private static final List<String> LOGICAL = List.of("orders", "billing");

    @Test
    void workerSuffixIsAddedOnlyToConfiguredLogicalNames() {
        DatabaseNames names = new DatabaseNames(LOGICAL, 3);

        assertEquals("orders_w3", names.physical("orders"));
        assertEquals("billing_w3", names.physical("billing"));
        assertEquals("shared", names.physical("shared"));
        assertEquals("orders_archive", names.physical("orders_archive"));
    }

    @Test
    void withoutAWorkerEveryNameMapsToItself() {
        DatabaseNames names = new DatabaseNames(LOGICAL, null);

        assertEquals("orders", names.physical("orders"));
        assertEquals("billing", names.physical("billing"));
    }

    @Test
    void withoutConfiguredDatabasesAWorkerChangesNothing() {
        DatabaseNames names = new DatabaseNames(List.of(), 3);

        assertEquals("orders", names.physical("orders"));
        assertEquals(List.of(), names.workerDatabases());
    }

    @Test
    void workerZeroIsAWorker() {
        assertEquals("orders_w0", new DatabaseNames(LOGICAL, 0).physical("orders"));
    }

    @Test
    void templateNameDiffersFromLogicalAndWorkerNames() {
        DatabaseNames names = new DatabaseNames(LOGICAL, 3);

        assertEquals("orders_tpl", names.template("orders"));
    }

    @Test
    void workerDatabasesListEveryLogicalNameInConfigOrder() {
        assertEquals(List.of("orders_w12", "billing_w12"), new DatabaseNames(LOGICAL, 12).workerDatabases());
    }

    @Test
    void workerDatabasesNeedAWorker() {
        DatabaseNames names = new DatabaseNames(LOGICAL, null);

        assertThrows(IllegalStateException.class, names::workerDatabases);
        assertThrows(IllegalStateException.class, names::requireWorker);
    }

    @Test
    void longestAllowedLogicalNameStaysWithinMysqlLimitWithTheLargestWorker() {
        String longest = "a".repeat(52);

        String physical = new DatabaseNames(List.of(longest), Integer.MAX_VALUE).physical(longest);

        assertEquals(64, physical.length());
    }

    @Test
    void rejectsLogicalNamesThatCouldBreakOutOfAnIdentifier() {
        for (String name : new String[]{"", "1orders", "or-ders", "or ders", "orders;drop", "or`ders", "orders.x", "a".repeat(53)}) {
            assertThrows(IllegalArgumentException.class, () -> new DatabaseNames(List.of(name), 1), name);
        }
    }

    @Test
    void rejectsLogicalNamesThatCollideWithWorkerOrTemplateDatabases() {
        for (String name : new String[]{"orders_w3", "orders_tpl", "ato_meta"}) {
            assertThrows(IllegalArgumentException.class, () -> new DatabaseNames(List.of(name), 1), name);
        }
    }

    @Test
    void acceptsLogicalNamesThatOnlyLookLikeReservedOnes() {
        new DatabaseNames(List.of("orders_wx", "orders_tpl2", "w3", "tpl"), 1);
    }

    @Test
    void rejectsNegativeWorkers() {
        assertThrows(IllegalArgumentException.class, () -> new DatabaseNames(LOGICAL, -1));
    }

    @Test
    void jdbcUrlSchemaIsReplacedOnlyOnAnExactLogicalMatch() {
        DatabaseNames names = new DatabaseNames(LOGICAL, 4);

        assertEquals("jdbc:mysql://db:3306/orders_w4?useSSL=false", names.physicalJdbcUrl("jdbc:mysql://db:3306/orders?useSSL=false"));
        assertEquals("jdbc:mysql://db:3306/billing_w4", names.physicalJdbcUrl("jdbc:mysql://db:3306/billing"));
        assertEquals("jdbc:mysql://db:3306/orders_archive", names.physicalJdbcUrl("jdbc:mysql://db:3306/orders_archive"));
        assertEquals("jdbc:mysql://db:3306/my_orders", names.physicalJdbcUrl("jdbc:mysql://db:3306/my_orders"));
        assertEquals("jdbc:mysql://orders:3306/other", names.physicalJdbcUrl("jdbc:mysql://orders:3306/other"));
        assertEquals("jdbc:mysql://db:3306/", names.physicalJdbcUrl("jdbc:mysql://db:3306/"));
        assertEquals("jdbc:mysql://db:3306", names.physicalJdbcUrl("jdbc:mysql://db:3306"));
        assertEquals("jdbc:mysql:replication://a:3306,b:3306/orders_w4",
                names.physicalJdbcUrl("jdbc:mysql:replication://a:3306,b:3306/orders"));
    }

    @Test
    void jdbcUrlIsLeftAloneWithoutAWorkerOrWithoutConfiguredDatabases() {
        assertEquals("jdbc:mysql://db:3306/orders", new DatabaseNames(LOGICAL, null).physicalJdbcUrl("jdbc:mysql://db:3306/orders"));
        assertEquals("jdbc:mysql://db:3306/orders", new DatabaseNames(List.of(), 4).physicalJdbcUrl("jdbc:mysql://db:3306/orders"));
        assertEquals("jdbc:mysql://db:3306/orders", DatabaseNames.NONE.physicalJdbcUrl("jdbc:mysql://db:3306/orders"));
    }

    @Test
    void mapsBetweenLogicalTemplateAndWorkerNames() {
        DatabaseNames names = new DatabaseNames(LOGICAL, 4);

        assertEquals(Map.of("orders", "orders_tpl", "billing", "billing_tpl"), names.templateByLogical());
        assertEquals(Map.of("orders_tpl", "orders_w4", "billing_tpl", "billing_w4"), names.physicalByTemplate());
        assertEquals(Map.of("orders", "orders_w4", "billing", "billing_w4"), names.physicalByLogical());
    }

    @Test
    void logicalToPhysicalMapKeepsEveryNameWithoutAWorker() {
        assertEquals(Map.of("orders", "orders", "billing", "billing"), new DatabaseNames(LOGICAL, null).physicalByLogical());
    }
}
