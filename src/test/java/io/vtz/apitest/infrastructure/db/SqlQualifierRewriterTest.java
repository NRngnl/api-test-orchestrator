package io.vtz.apitest.infrastructure.db;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class SqlQualifierRewriterTest {
    private static String rewrite(String sql) {
        return SqlQualifierRewriter.replaceQualifier(sql, "orders", "orders_w3");
    }

    @Test
    void replacesBacktickQualifiersInViewDefinitions() {
        assertEquals("CREATE VIEW `orders_w3`.`v` AS select `orders_w3`.`t`.`id` AS `id` from `orders_w3`.`t`",
                rewrite("CREATE VIEW `orders`.`v` AS select `orders`.`t`.`id` AS `id` from `orders`.`t`"));
    }

    @Test
    void replacesUnquotedQualifiers() {
        assertEquals("INSERT INTO orders_w3.audit (note) VALUES ('x')", rewrite("INSERT INTO orders.audit (note) VALUES ('x')"));
    }

    @Test
    void leavesStringLiteralsUntouched() {
        assertEquals("SELECT 'orders.t', \"orders.t\", 'it''s orders.t', 'a\\'orders.t' FROM orders_w3.t",
                rewrite("SELECT 'orders.t', \"orders.t\", 'it''s orders.t', 'a\\'orders.t' FROM orders.t"));
    }

    @Test
    void leavesCommentsUntouched() {
        assertEquals("SELECT 1 -- orders.t\n# orders.t\n/* orders.t */ FROM orders_w3.t",
                rewrite("SELECT 1 -- orders.t\n# orders.t\n/* orders.t */ FROM orders.t"));
    }

    @Test
    void leavesNamesThatOnlyStartOrEndLikeTheQualifier() {
        String sql = "SELECT orders_archive.id, my_orders.id, orders2.id, `orders_archive`.`t`, `my_orders`.`t` FROM x";

        assertEquals(sql, rewrite(sql));
    }

    @Test
    void leavesNamesNotFollowedByADot() {
        String sql = "SELECT orders FROM t WHERE orders = 1 AND `orders` = 2";

        assertEquals(sql, rewrite(sql));
    }

    @Test
    void leavesATableNamedLikeTheQualifierWhenItFollowsAnotherQualifier() {
        assertEquals("SELECT `orders_w3`.`orders`.`id` FROM `orders_w3`.`orders`",
                rewrite("SELECT `orders`.`orders`.`id` FROM `orders`.`orders`"));
        assertEquals("SELECT other.orders.id FROM other.orders", rewrite("SELECT other.orders.id FROM other.orders"));
    }

    @Test
    void handlesEscapedBackticksAndUnterminatedInput() {
        assertEquals("SELECT `a``orders`.`t` FROM `orders_w3`.`t`", rewrite("SELECT `a``orders`.`t` FROM `orders`.`t`"));
        assertEquals("SELECT `orders", rewrite("SELECT `orders"));
        assertEquals("SELECT 'orders.t", rewrite("SELECT 'orders.t"));
        assertEquals("`", rewrite("`"));
    }

    @Test
    void doesNotTreatDoubleDashWithoutSpaceAsAComment() {
        assertEquals("SELECT 1--orders_w3.t", rewrite("SELECT 1--orders.t"));
    }

    @Test
    void mapsSeveralQualifiersInOnePassWithoutRewritingTheirReplacements() {
        Map<String, String> mapping = Map.of("orders", "billing", "billing", "orders_w3");

        assertEquals("SELECT billing.t.id, orders_w3.t.id, `billing`.`t` FROM orders_w3.u",
                SqlQualifierRewriter.replaceQualifiers("SELECT orders.t.id, billing.t.id, `orders`.`t` FROM billing.u", mapping));
    }

    @Test
    void anEmptyMappingChangesNothing() {
        assertEquals("SELECT orders.t FROM x", SqlQualifierRewriter.replaceQualifiers("SELECT orders.t FROM x", Map.of()));
    }

    @Test
    void mentionsAnyFindsNamesOutsideStringsAndCommentsWhateverFollowsThem() {
        assertEquals(true, SqlQualifierRewriter.mentionsAny("INSERT INTO orders . audit VALUES (1)", List.of("orders")));
        assertEquals(true, SqlQualifierRewriter.mentionsAny("SELECT `orders`.t", List.of("orders")));
        assertEquals(false, SqlQualifierRewriter.mentionsAny("SELECT 'orders.t' -- orders.t\n/* orders */, orders_w3.t", List.of("orders")));
    }

    @Test
    void returnsSameStringInstanceWhenSqlHasNoDotOrNoMatchingQualifier() {
        String noDot = "SELECT id, name FROM orders WHERE id = 1";
        String dotWithoutMatch = "SELECT t.id FROM other.items t WHERE t.status = 'orders.t'";

        assertSame(noDot, rewrite(noDot));
        assertSame(dotWithoutMatch, rewrite(dotWithoutMatch));
    }
}
