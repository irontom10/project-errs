package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/** Portable-compatibility companion of WorkOrderPartAliasSearchTest
 *  (same pattern as net.errs.portable.H2GridSqlCompatTest): the WO
 *  part picker SQL must run on the portable H2 MODE=MySQL dialect
 *  exactly as on MySQL — CONCAT/CASE/EXISTS only, no MySQL-isms.
 *  Executes the production WorkOrderViewService.partSearch against an
 *  in-memory H2 store with the production parts/part_aliases column
 *  shapes (portable-v1.sql:170-203). partSearch never touches the
 *  engine, so a null EngineHolder is honest here. */
class WorkOrderPartSearchCompatTest {

    /** Mirrors PortableStore.OPTIONS — the exact portable H2 dialect. */
    private static final String OPTIONS = ";MODE=MySQL;DATABASE_TO_LOWER=TRUE"
            + ";NON_KEYWORDS=VALUE,YEAR,MONTH,DAY,KEY,USER,POSITION,RANK";

    private static void exec(Connection c, String sql) throws Exception {
        try (var s = c.createStatement()) {
            s.execute(sql);
        }
    }

    @Test
    void partSearchSqlRunsOnPortableH2WithAliasPrecedence()
            throws Exception {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:compat_" + UUID.randomUUID()
                + OPTIONS + ";DB_CLOSE_DELAY=-1");
        try (Connection c = source.getConnection()) {
            exec(c, "CREATE TABLE parts ("
                    + " part_id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + " part_number VARCHAR(100) NOT NULL,"
                    + " description VARCHAR(500) NOT NULL,"
                    + " stock_item BOOLEAN NOT NULL DEFAULT TRUE,"
                    + " minimum_quantity DECIMAL(18,4))");
            exec(c, "CREATE TABLE part_aliases ("
                    + " alias_id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + " part_id BIGINT NOT NULL,"
                    + " alternate_number VARCHAR(120),"
                    + " alias_kind VARCHAR(20) NOT NULL"
                    + " DEFAULT 'alternate')");
            exec(c, "INSERT INTO parts (part_number, description)"
                    + " VALUES ('H2-HOST', 'host')");
            exec(c, "INSERT INTO parts (part_number, description)"
                    + " VALUES ('H2-XYZ', 'decoy')");
            exec(c, "INSERT INTO part_aliases (part_id,"
                    + " alternate_number, alias_kind)"
                    + " VALUES (1, 'H2-ALIAS', 'alternate')");
            exec(c, "INSERT INTO part_aliases (part_id,"
                    + " alternate_number, alias_kind)"
                    + " VALUES (1, 'H2-SKU', 'sku')");
        }
        WorkOrderViewService view = new WorkOrderViewService(source, null,
                null);
        // Exact alias hit resolves the host exactly once, ranked ahead
        // of the prefix decoy (H2-XYZ prefix-matches H2-ALIAS? no —
        // the decoy only matches through the contains tiers; either
        // way the exact hit leads and the host appears once).
        List<Map<String, Object>> hits = view.partSearch("H2-ALIAS", 20);
        assertEquals(1, hits.size());
        assertEquals("H2-HOST", hits.get(0).get("number"));
        // The sku kind resolves too.
        assertEquals(1, view.partSearch("H2-SKU", 20).size());
        // Own number + description still match.
        assertEquals(1, view.partSearch("H2-HOST", 20).size());
        assertEquals(1, view.partSearch("host", 20).size());
        // Cap respected.
        assertTrue(view.partSearch("", 1).size() <= 1);
        // Unknown query -> nothing.
        assertTrue(view.partSearch("H2-NOPE", 20).isEmpty());
    }

    @Test
    void containsTierBeatsDescriptionOnPortableH2() throws Exception {
        // The contains-tier split (number substring rank 2 ahead of
        // description-only rank 3) must run on the portable H2
        // MODE=MySQL dialect exactly as on MySQL: CONCAT('%',?,'%')
        // + CASE/WHEN only, no MySQL-isms. 'H2-000' sorts ahead of
        // 'H2-9-H2DESC' alphabetically, so the pre-split tie breaker
        // would rank the description part first.
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:compat_" + UUID.randomUUID()
                + OPTIONS + ";DB_CLOSE_DELAY=-1");
        try (Connection c = source.getConnection()) {
            exec(c, "CREATE TABLE parts ("
                    + " part_id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + " part_number VARCHAR(100) NOT NULL,"
                    + " description VARCHAR(500) NOT NULL,"
                    + " stock_item BOOLEAN NOT NULL DEFAULT TRUE,"
                    + " minimum_quantity DECIMAL(18,4))");
            exec(c, "CREATE TABLE part_aliases ("
                    + " alias_id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + " part_id BIGINT NOT NULL,"
                    + " alternate_number VARCHAR(120),"
                    + " alias_kind VARCHAR(20) NOT NULL"
                    + " DEFAULT 'alternate')");
            exec(c, "INSERT INTO parts (part_number, description)"
                    + " VALUES ('H2-000', 'H2DESC widget')");
            exec(c, "INSERT INTO parts (part_number, description)"
                    + " VALUES ('H2-9-H2DESC', 'plain')");
        }
        WorkOrderViewService view = new WorkOrderViewService(source, null,
                null);
        List<Map<String, Object>> hits = view.partSearch("H2DESC", 20);
        assertEquals(2, hits.size());
        assertEquals("H2-9-H2DESC", hits.get(0).get("number"),
                "number substring hit ranks above the description hit");
        assertEquals("H2-000", hits.get(1).get("number"));
    }
}
