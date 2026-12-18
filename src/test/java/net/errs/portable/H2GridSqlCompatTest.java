package net.errs.portable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.errs.common.web.ListGrid;
import net.errs.internal.accounting.AccountingService;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.employees.EmployeesService;
import net.errs.internal.inspection.InspectionService;
import net.errs.internal.reports.customers.CustomerReportSelectorService;
import net.errs.internal.reminders.ReminderService;
import net.errs.internal.workorder.WorkOrderPageController;
import net.errs.internal.workorder.WorkOrderViewService;
import org.junit.jupiter.api.Test;

/** QA-OFFICE F2/F3 (2026-15): portable is the DEFAULT profile and runs
 *  on H2 MODE=MySQL. MySQL-isms in shared grid SQL 500 every fresh
 *  install: DATE_ADD(?, INTERVAL 1 DAY) kills every date-Max filter
 *  (F2), DATEDIFF(d1, d2) kills the whole AR aging page (F3). These
 *  tests execute the real production SQL fragments against the same
 *  H2 dialect options PortableStore uses. */
class H2GridSqlCompatTest {

    /** Mirrors PortableStore.OPTIONS — the exact portable H2 dialect. */
    private static final String OPTIONS = ";MODE=MySQL;DATABASE_TO_LOWER=TRUE"
            + ";NON_KEYWORDS=VALUE,YEAR,MONTH,DAY,KEY,USER,POSITION,RANK";

    private java.sql.Connection h2() throws Exception {
        return DriverManager.getConnection(
                "jdbc:h2:mem:compat_" + UUID.randomUUID() + OPTIONS);
    }

    /** F2: the shared grid's date-Max filter must execute on H2 and
     *  keep the inclusive ending-day semantics. */
    @Test
    void dateMaxFilterExecutesOnH2WithEndingDayInclusive() throws Exception {
        var columns = List.of(
                new ListGrid.Column("due", "Due", "date", "r.due_on"));
        var filter = ListGrid.filters(
                Map.of("f_dueMax", "2026-12-31"), columns);
        assertFalse(filter.sql().contains("DATE_ADD"),
                "DATE_ADD(?, INTERVAL 1 DAY) is a MySQL-ism H2 2.x does not absorb");
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE r (due_on DATE)");
            c.createStatement().execute(
                    "INSERT INTO r VALUES (DATE '2026-12-31')");
            c.createStatement().execute(
                    "INSERT INTO r VALUES (DATE '2027-01-01')");
            try (var ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM r WHERE 1=1" + filter.sql())) {
                var args = filter.args();
                for (int i = 0; i < args.size(); i++)
                    ps.setObject(i + 1, args.get(i));
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(1L, rs.getLong(1),
                            "ending day inclusive on H2");
                }
            }
        }
    }

    /** F3: the aging bucket expression must execute on H2; the
     *  two-argument DATEDIFF(d1, d2) form is unsupported there and
     *  took the whole page down. Boundaries mirror bucket(long):
     *  30/60/90, NULL issued date ages as zero days. */
    @Test
    void agingBucketExecutesOnH2() throws Exception {
        String bucket = AccountingService.agingColumns().stream()
                .filter(c -> c.key().equals("bucket"))
                .findFirst().orElseThrow().sql();
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE i (issued_on DATE)");
            c.createStatement().execute(
                    "INSERT INTO i VALUES (CURRENT_DATE), (NULL)");
            try (var ps = c.prepareStatement(
                    "SELECT " + bucket + " FROM i")) {
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals("0-30", rs.getString(1),
                            "issued today ages as 0-30");
                    rs.next();
                    assertEquals("0-30", rs.getString(1),
                            "NULL issued date ages as zero days");
                }
            }
        }
    }

    /** Parity D: the customer general-search phone fragment (legacy
     *  frmCustomerSearchHistory PhoneNumber filter, corpus 84186) is
     *  shared list/grid SQL — it must execute on the portable H2
     *  MODE=MySQL dialect as well. */
    @Test
    void customerPhoneSearchPredicateExecutesOnH2() throws Exception {
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE customers"
                    + " (customer_id BIGINT, company_name VARCHAR(200))");
            c.createStatement().execute(
                    "CREATE TABLE customer_contacts"
                    + " (customer_id BIGINT, phone VARCHAR(40))");
            c.createStatement().execute(
                    "INSERT INTO customers VALUES (1, 'One'), (2, 'Two')");
            c.createStatement().execute(
                    "INSERT INTO customer_contacts VALUES"
                    + " (2, '555-019-2837')");
            String sql = "SELECT c.customer_id FROM customers c"
                    + " WHERE (COALESCE(c.company_name, '') LIKE ?"
                    + CustomerService.phoneSearchPredicate() + ")"
                    + " ORDER BY c.customer_id";
            try (var ps = c.prepareStatement(sql)) {
                ps.setString(1, "%nomatch%");
                ps.setString(2, "%2837%");
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(2L, rs.getLong(1),
                            "phone fragment matches on H2");
                    assertFalse(rs.next(),
                            "non-matching customer stays out");
                }
            }
        }
    }

    /** Parity D: the labor-reminder generation SQL (frmCRCreateLabor:
     *  plan-name lookup by the labor-bound name, shop-scoped;
     *  last-odometer scalar excluding void/deleted work orders) is
     *  shared SQL and must execute on the portable H2 MODE=MySQL
     *  dialect. */
    @Test
    void laborReminderSqlExecutesOnH2() throws Exception {
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE maintenance_plans"
                    + " (maintenance_plan_id BIGINT, name VARCHAR(200),"
                    + " shop_id BIGINT)");
            c.createStatement().execute(
                    "CREATE TABLE work_orders (asset_id BIGINT,"
                    + " odometer_out BIGINT, status VARCHAR(20),"
                    + " deleted_at TIMESTAMP)");
            // same-named plans in two shops: the foreign row carries the
            // LOWER id, so an unscoped lookup would pick it first
            c.createStatement().execute(
                    "INSERT INTO maintenance_plans VALUES"
                    + " (6, 'Z1 Alpha', 999), (7, 'Z1 Alpha', 363)");
            c.createStatement().execute(
                    "INSERT INTO work_orders VALUES (3, 500, 'open', NULL),"
                    + " (3, NULL, 'void', NULL),"
                    + " (3, 900, 'open', CURRENT_TIMESTAMP)");
            try (var ps = c.prepareStatement(
                    ReminderService.planNameLookupSql())) {
                ps.setString(1, "Z1 Alpha");
                ps.setLong(2, 363L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(7L, rs.getLong(1),
                            "shop-scoped plan name lookup on H2");
                    assertFalse(rs.next());
                }
            }
            try (var ps = c.prepareStatement(
                    ReminderService.lastOdometerSql())) {
                ps.setLong(1, 3L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(500L, rs.getLong(1),
                            "void and deleted work orders do not raise"
                            + " the last odometer on H2");
                }
            }
        }
    }

    /** Parity WOSAFE: the frmWOSafeSub lane SQL (template library list
     *  with item count + search, per-WO and per-asset inspection
     *  history, recorded results in template line order) is shared SQL
     *  and must execute on the portable H2 MODE=MySQL dialect. */
    @Test
    void inspectionSqlExecutesOnH2() throws Exception {
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE inspection_templates (inspection_template_id BIGINT,"
                    + " code VARCHAR(100), name VARCHAR(200), active BOOLEAN)");
            c.createStatement().execute(
                    "CREATE TABLE inspection_template_items (inspection_item_id BIGINT,"
                    + " inspection_template_id BIGINT, item_code VARCHAR(100),"
                    + " label VARCHAR(200), value_kind VARCHAR(20), unit VARCHAR(30),"
                    + " line_number INT)");
            c.createStatement().execute(
                    "CREATE TABLE inspections (inspection_id BIGINT,"
                    + " inspection_template_id BIGINT, work_order_id BIGINT,"
                    + " asset_id BIGINT, inspected_at TIMESTAMP, notes TEXT)");
            c.createStatement().execute(
                    "CREATE TABLE inspection_results (inspection_id BIGINT,"
                    + " inspection_item_id BIGINT, boolean_value BOOLEAN,"
                    + " number_value DECIMAL(20,5), text_value TEXT,"
                    + " condition_code VARCHAR(30))");
            c.createStatement().execute(
                    "INSERT INTO inspection_templates VALUES"
                    + " (1, 'SAFETY', 'Vehicle Safety Inspection', TRUE)");
            c.createStatement().execute(
                    "INSERT INTO inspection_template_items VALUES"
                    + " (11, 1, 'RFTread', 'Right Front Tire Tread',"
                    + " 'text', NULL, 2), (12, 1, 'RFPSI',"
                    + " 'Right Front Tire Pressure', 'number', 'PSI', 1)");
            c.createStatement().execute(
                    "INSERT INTO inspections VALUES"
                    + " (100, 1, 4946, 56, TIMESTAMP '2026-12-17 10:00:00',"
                    + " NULL)");
            c.createStatement().execute(
                    "INSERT INTO inspection_results VALUES"
                    + " (100, 11, NULL, NULL, '12/32', NULL),"
                    + " (100, 12, NULL, 80, NULL, NULL)");
            // Template list: empty search returns the template with its
            // item count; a non-matching needle returns nothing.
            try (var ps = c.prepareStatement(
                    InspectionService.templateListSql())) {
                ps.setString(1, "");
                ps.setString(2, "%");
                ps.setString(3, "%");
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(1L, rs.getLong(1),
                            "SAFETY template lists on H2");
                    assertEquals(2, rs.getInt(5),
                            "item_count subquery works on H2");
                    assertFalse(rs.next());
                }
            }
            try (var ps = c.prepareStatement(
                    InspectionService.templateListSql())) {
                ps.setString(1, "ZZZNOMATCH");
                ps.setString(2, "%ZZZNOMATCH%");
                ps.setString(3, "%ZZZNOMATCH%");
                try (var rs = ps.executeQuery()) {
                    assertFalse(rs.next(),
                            "empty-match state stays empty on H2");
                }
            }
            // Per-WO history.
            try (var ps = c.prepareStatement(
                    InspectionService.inspectionListSql())) {
                ps.setLong(1, 4946L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(100L, rs.getLong(1),
                            "WO history lists on H2");
                    assertEquals("SAFETY", rs.getString(3));
                    assertFalse(rs.next());
                }
            }
            // Per-asset history.
            try (var ps = c.prepareStatement(
                    InspectionService.assetInspectionListSql())) {
                ps.setLong(1, 56L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(100L, rs.getLong(1),
                            "asset history lists on H2");
                    assertFalse(rs.next());
                }
            }
            // Recorded results come back in template line order.
            try (var ps = c.prepareStatement(
                    InspectionService.inspectionResultsSql())) {
                ps.setLong(1, 100L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals("RFPSI", rs.getString(5),
                            "line 1 (number) first on H2");
                    rs.next();
                    assertEquals("RFTread", rs.getString(5),
                            "line 2 (text) second on H2");
                    assertFalse(rs.next());
                }
            }
        }
    }

    /** Round-8 wave G (0023): the REAL commission-summary fragment
     *  (LaborService.commissionSummarySql — not a mirror) must execute
     *  on the portable H2 MODE=MySQL dialect over the full baseline:
     *  the UNION ALL aggregation, the COALESCE eid sentinel join, the
     *  day-inclusive Between binds and the (unattributed) row all
     *  survive the dialect. */
    @Test
    void commissionSummarySqlExecutesOnH2() throws Exception {
        try (var c = h2()) {
            PortableStore.initialize(c);
            try (var s = c.createStatement()) {
                s.executeUpdate("INSERT INTO shops (name, currency_code)"
                        + " VALUES ('COMM-COMPAT', 'USD')");
            }
            long shopId;
            long custId;
            long empId;
            try (var rs = c.createStatement().executeQuery(
                    "SELECT shop_id FROM shops"
                    + " WHERE name = 'COMM-COMPAT'")) {
                rs.next();
                shopId = rs.getLong(1);
            }
            try (var s = c.createStatement()) {
                s.executeUpdate("INSERT INTO employees"
                        + " (employee_code, first_name, last_name)"
                        + " VALUES ('COMM-C', 'Chief', 'Sullivan')");
                s.executeUpdate("INSERT INTO customers"
                        + " (customer_kind, company_name)"
                        + " VALUES ('business', 'COMM-C')");
            }
            try (var rs = c.createStatement().executeQuery(
                    "SELECT customer_id FROM customers"
                    + " WHERE company_name = 'COMM-C'")) {
                rs.next();
                custId = rs.getLong(1);
            }
            try (var rs = c.createStatement().executeQuery(
                    "SELECT employee_id FROM employees"
                    + " WHERE employee_code = 'COMM-C'")) {
                rs.next();
                empId = rs.getLong(1);
            }
            try (var s = c.createStatement()) {
                s.executeUpdate("INSERT INTO work_orders"
                        + " (work_order_number, shop_id, customer_id)"
                        + " VALUES ('COMM-C', " + shopId + ", " + custId
                        + ")");
                s.executeUpdate("INSERT INTO work_order_labor"
                        + " (work_order_id, line_number, description,"
                        + " estimated_hours, hourly_rate, employee_id,"
                        + " lcomp, lcomp_date) VALUES (1, 1, 'comm',"
                        + " 2.0, 80.00, " + empId + ", TRUE, TIMESTAMP"
                        + " '2026-03-02 09:30:00')");
                s.executeUpdate("INSERT INTO work_order_labor"
                        + " (work_order_id, line_number, description,"
                        + " estimated_hours, hourly_rate, employee_id,"
                        + " lcomp, lcomp_date) VALUES (1, 2, 'out',"
                        + " 1.0, 80.00, " + empId + ", TRUE, TIMESTAMP"
                        + " '2025-01-01 09:30:00')");
                s.executeUpdate("INSERT INTO work_order_parts"
                        + " (work_order_id, line_number, description,"
                        + " quantity, unit_price, pcomp, pcomp_date)"
                        + " VALUES (1, 1, 'part', 2, 9.50, TRUE,"
                        + " TIMESTAMP '2007-05-07 00:00:00')");
            }
            var q = net.errs.internal.labor.LaborService
                    .commissionSummarySql(
                            java.time.LocalDate.of(2026, 3, 1),
                            java.time.LocalDate.of(2026, 3, 31),
                            null, shopId);
            try (var ps = c.prepareStatement(q.sql())) {
                var args = q.args();
                for (int i = 0; i < args.size(); i++) {
                    ps.setObject(i + 1, args.get(i));
                }
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals("Chief Sullivan", rs.getString(3),
                            "the employee name concatenates on H2");
                    assertEquals(1L, rs.getLong(4),
                            "only the in-window LComp line counts");
                    assertEquals(0, new java.math.BigDecimal("160.00")
                            .compareTo(rs.getBigDecimal(5)),
                            "labor commission on H2");
                    assertEquals(0L, rs.getLong(6),
                            "Chief has no attributed parts line");
                    assertTrue(rs.next(),
                            "the unattributed line surfaces on H2");
                    assertEquals("(unattributed)", rs.getString(3));
                    assertEquals(1L, rs.getLong(6),
                            "the parts line spans all periods");
                    assertEquals(0, new java.math.BigDecimal("19.00")
                            .compareTo(rs.getBigDecimal(7)),
                            "parts commission on H2");
                }
            }
        }
    }

    /** Parity wave G (0023): the real migration file must execute on
     *  the portable H2 MODE=MySQL dialect against a pre-0023 shape —
     *  the errs_db_2 convergence path (one ALTER per column, the
     *  parts employee FK and the customer_alts create). The H2
     *  baseline bakes the same effects (MigrationRunnerTest.
     *  commissionAltConverges proves the record-without-rerun path). */
    @Test
    void commissionAltMigrationSqlExecutesOnH2() throws Exception {
        try (var c = h2()) {
            // Pre-0023 shape: baseline tables WITHOUT the commission
            // columns and no customer_alts (errs_db_2-like).
            c.createStatement().execute(
                    "CREATE TABLE employees (employee_id BIGINT"
                    + " AUTO_INCREMENT PRIMARY KEY)");
            c.createStatement().execute(
                    "CREATE TABLE customers (customer_id BIGINT"
                    + " AUTO_INCREMENT PRIMARY KEY)");
            c.createStatement().execute(
                    "CREATE TABLE work_orders (work_order_id BIGINT"
                    + " PRIMARY KEY, shop_id BIGINT NOT NULL)");
            c.createStatement().execute(
                    "CREATE TABLE work_order_labor (work_order_labor_id"
                    + " BIGINT AUTO_INCREMENT PRIMARY KEY, work_order_id"
                    + " BIGINT NOT NULL, line_number INT NOT NULL,"
                    + " description TEXT NOT NULL, hourly_rate"
                    + " DECIMAL(19,4) NOT NULL)");
            c.createStatement().execute(
                    "CREATE TABLE work_order_parts (work_order_part_id"
                    + " BIGINT AUTO_INCREMENT PRIMARY KEY, work_order_id"
                    + " BIGINT NOT NULL, line_number INT NOT NULL,"
                    + " description VARCHAR(500) NOT NULL, quantity"
                    + " DECIMAL(18,4) NOT NULL, unit_price"
                    + " DECIMAL(19,4) NOT NULL)");
            String ddl;
            try (var in = getClass().getResourceAsStream(
                    "/db/commission-alt-migration-0023.sql")) {
                ddl = new String(in.readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
            }
            StringBuilder stripped = new StringBuilder();
            for (String line : ddl.split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.startsWith("--")) {
                    stripped.append(line).append('\n');
                }
            }
            for (String statement : stripped.toString().split(";")) {
                String trimmed = statement.trim();
                if (!trimmed.isEmpty()) {
                    c.createStatement().execute(trimmed);
                }
            }
            // The ALTERs landed: columns parse, defaults hold.
            c.createStatement().execute(
                    "INSERT INTO employees (employee_id) VALUES (5)");
            c.createStatement().execute(
                    "INSERT INTO customers (customer_id) VALUES (9)");
            c.createStatement().execute(
                    "INSERT INTO work_orders VALUES (1, 7)");
            c.createStatement().execute(
                    "INSERT INTO work_order_labor (work_order_id,"
                    + " line_number, description, hourly_rate)"
                    + " VALUES (1, 1, 'R and R', 80)");
            c.createStatement().execute(
                    "INSERT INTO work_order_parts (work_order_id,"
                    + " line_number, description, quantity, unit_price)"
                    + " VALUES (1, 1, 'HOSE', 1, 72.77)");
            try (var rs = c.createStatement().executeQuery(
                    "SELECT lcomp, lcomp_date FROM work_order_labor")) {
                rs.next();
                assertFalse(rs.getBoolean(1),
                        "lcomp defaults FALSE on the ALTER path");
                assertEquals(null, rs.getTimestamp(2),
                        "lcomp_date defaults NULL");
            }
            try (var rs = c.createStatement().executeQuery(
                    "SELECT pcomp, pcomp_date, employee_id"
                    + " FROM work_order_parts")) {
                rs.next();
                assertFalse(rs.getBoolean(1),
                        "pcomp defaults FALSE on the ALTER path");
                assertEquals(null, rs.getTimestamp(2),
                        "pcomp_date defaults NULL");
                assertEquals(null, rs.getObject(3),
                        "employee_id defaults NULL");
            }
            // The parts employee FK holds (0023 effect).
            c.createStatement().execute(
                    "UPDATE work_order_parts SET employee_id = 5");
            try (var ps = c.prepareStatement(
                    "UPDATE work_order_parts SET employee_id = ?"
                    + " WHERE work_order_part_id = 1")) {
                ps.setLong(1, 99L);
                assertThrows(java.sql.SQLException.class,
                        ps::executeUpdate,
                        "unknown employee violates fk_wo_part_employee");
            }
            // customer_alts exists with the customer contact shape.
            c.createStatement().execute(
                    "INSERT INTO customer_alts (customer_id, company_name,"
                    + " contact_first_name, contact_last_name,"
                    + " phone_number) VALUES (9, 'Alt Co', 'Chief',"
                    + " 'Sullivan', '2293193454')");
            try (var rs = c.createStatement().executeQuery(
                    "SELECT company_name, phone_number FROM customer_alts"
                    + " WHERE customer_id = 9")) {
                rs.next();
                assertEquals("Alt Co", rs.getString(1));
                assertEquals("2293193454", rs.getString(2));
            }
        }
    }

    /** Parity banking lane: the 0022 banking SQL must survive the
     *  portable H2 MODE=MySQL dialect — the check-writer prefs
     *  upsert (ON DUPLICATE KEY UPDATE ... VALUES()), the frmDeposit
     *  unlinked-receipt anti-join (TRIM/CONCAT label) and the
     *  rptCashDraw tender sums. The real migration DDL and the real
     *  production SQL fragments run here, not mirrors. */
    @Test
    void bankingSqlExecutesOnH2() throws Exception {
        try (var c = h2()) {
            String ddl;
            try (var in = getClass().getResourceAsStream(
                    "/db/banking-migration-0022.sql")) {
                ddl = new String(in.readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
            }
            StringBuilder stripped = new StringBuilder();
            for (String line : ddl.split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.startsWith("--")) {
                    stripped.append(line).append('\n');
                }
            }
            for (String statement : stripped.toString().split(";")) {
                String trimmed = statement.trim();
                if (!trimmed.isEmpty()) {
                    c.createStatement().execute(trimmed);
                }
            }
            // minimal receipt-side tables (not part of 0022)
            c.createStatement().execute(
                    "CREATE TABLE customers (customer_id BIGINT PRIMARY KEY,"
                    + " company_name VARCHAR(200), first_name VARCHAR(100),"
                    + " last_name VARCHAR(100))");
            c.createStatement().execute(
                    "CREATE TABLE customer_payments (customer_payment_id"
                    + " BIGINT AUTO_INCREMENT PRIMARY KEY, shop_id BIGINT,"
                    + " customer_id BIGINT, payment_kind VARCHAR(20),"
                    + " payment_method VARCHAR(30), amount DECIMAL(19,2),"
                    + " received_at TIMESTAMP, reference VARCHAR(150))");
            c.createStatement().execute(
                    "INSERT INTO customers VALUES (1, 'ACME', NULL, NULL)");
            c.createStatement().execute(
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at,"
                    + " reference) VALUES (7, 1, 'receipt', 'CHECK', 30.00,"
                    + " TIMESTAMP '2026-12-17 10:00:00', 'R1')");
            c.createStatement().execute(
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at,"
                    + " reference) VALUES (7, 1, 'receipt', 'Cash', 20.00,"
                    + " TIMESTAMP '2026-12-17 11:00:00', 'R2')");

            // 1. writer-prefs upsert: insert then update, one row
            try (var ps = c.prepareStatement(
                    net.errs.internal.banking.BankingService
                            .WRITER_PREFS_UPSERT_SQL)) {
                ps.setLong(1, 7L);
                ps.setString(2, "First");
                ps.setString(3, "1 Bank St");
                ps.setString(4, null);
                ps.setString(5, "Springfield IL");
                ps.setString(6, "555");
                ps.setString(7, "100");
                ps.executeUpdate();
                ps.setLong(1, 7L);
                ps.setString(2, "Second");
                ps.setString(3, "1 Bank St");
                ps.setString(4, null);
                ps.setString(5, "Springfield IL");
                ps.setString(6, "555");
                ps.setString(7, "100");
                ps.executeUpdate();
            }
            try (var rs = c.createStatement().executeQuery(
                    "SELECT COUNT(*) FROM check_writer_prefs"
                    + " WHERE shop_id = 7")) {
                rs.next();
                assertEquals(1L, rs.getLong(1),
                        "upsert keeps one row per shop on H2");
            }
            try (var rs = c.createStatement().executeQuery(
                    "SELECT company_name FROM check_writer_prefs"
                    + " WHERE shop_id = 7")) {
                rs.next();
                assertEquals("Second", rs.getString(1),
                        "upsert updates on H2");
            }

            // 2. unlinked-receipt anti-join
            try (var ps = c.prepareStatement(
                    net.errs.internal.banking.BankingService
                            .UNLINKED_RECEIPTS_SQL)) {
                ps.setLong(1, 7L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals("ACME", rs.getString(3).trim(),
                            "customer label TRIM/CONCAT on H2");
                    assertEquals("CHECK", rs.getString(4));
                    assertEquals(0, rs.getBigDecimal(5).compareTo(
                            new java.math.BigDecimal("30.00")));
                    rs.next();
                    assertEquals("Cash", rs.getString(4));
                    assertFalse(rs.next(), "exactly two unlinked");
                }
            }
            c.createStatement().execute(
                    "INSERT INTO deposit_links (shop_id, trans_id,"
                    + " customer_payment_id) VALUES (7, 1, 1)");
            try (var ps = c.prepareStatement(
                    net.errs.internal.banking.BankingService
                            .UNLINKED_RECEIPTS_SQL)) {
                ps.setLong(1, 7L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals("Cash", rs.getString(4),
                            "linked receipt drops out on H2");
                    assertFalse(rs.next());
                }
            }

            // 3. drawer tender sums
            try (var ps = c.prepareStatement(
                    net.errs.internal.banking.BankingService
                            .DRAWER_TENDER_CHECKS_SQL)) {
                ps.setLong(1, 7L);
                ps.setTimestamp(2, java.sql.Timestamp.valueOf(
                        java.time.LocalDate.of(2026, 12, 17)
                                .atStartOfDay()));
                ps.setTimestamp(3, java.sql.Timestamp.valueOf(
                        java.time.LocalDate.of(2026, 12, 18)
                                .atStartOfDay()));
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(0, rs.getBigDecimal(1).compareTo(
                            new java.math.BigDecimal("30.00")),
                            "CHECK tender sums on H2");
                }
            }
            try (var ps = c.prepareStatement(
                    net.errs.internal.banking.BankingService
                            .DRAWER_TENDER_CASH_SQL)) {
                ps.setLong(1, 7L);
                ps.setTimestamp(2, java.sql.Timestamp.valueOf(
                        java.time.LocalDate.of(2026, 12, 17)
                                .atStartOfDay()));
                ps.setTimestamp(3, java.sql.Timestamp.valueOf(
                        java.time.LocalDate.of(2026, 12, 18)
                                .atStartOfDay()));
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(0, rs.getBigDecimal(1).compareTo(
                            new java.math.BigDecimal("20.00")),
                            "non-CHECK tender sums on H2");
                }
            }
        }
    }

    /** Round-8 wave F (errs-r8-live-evidence): the new-WO Customer
     *  Search results SELECT — the THREE-column legacy datasheet
     *  (Name | Company Name | Phone Number) with the effective-name
     *  expression, the raw company column and the vehicle-EXISTS
     *  filters — is shared SQL and must execute on the portable
     *  H2 MODE=MySQL dialect. The production fragment runs here with
     *  typed binds (empty-string filters + row limit), never mirrors. */
    @Test
    void customerSearchSqlExecutesOnH2() throws Exception {
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE customers (customer_id BIGINT,"
                    + " customer_kind VARCHAR(16), company_name VARCHAR(200),"
                    + " first_name VARCHAR(100), last_name VARCHAR(100),"
                    + " deleted_at TIMESTAMP)");
            c.createStatement().execute(
                    "CREATE TABLE customer_contacts (customer_id BIGINT,"
                    + " phone VARCHAR(40), is_primary BOOLEAN)");
            c.createStatement().execute(
                    "CREATE TABLE assets (asset_id BIGINT,"
                    + " license_plate VARCHAR(30), vin VARCHAR(50),"
                    + " manufacturer VARCHAR(120), model VARCHAR(120),"
                    + " deleted_at TIMESTAMP)");
            c.createStatement().execute(
                    "CREATE TABLE asset_customer_links (asset_id BIGINT,"
                    + " customer_id BIGINT, valid_until DATE)");
            c.createStatement().execute(
                    "INSERT INTO customers VALUES"
                    + " (1, 'business', 'R8F ACME', 'Bee', 'Businessson',"
                    + " NULL), (2, 'person', NULL, 'Pat', 'Person', NULL)");
            c.createStatement().execute(
                    "INSERT INTO customer_contacts VALUES"
                    + " (1, '555-0100', TRUE)");
            c.createStatement().execute(
                    "INSERT INTO assets VALUES"
                    + " (10, 'R8F-1', 'VIN10', 'PETERBILT', '320', NULL)");
            c.createStatement().execute(
                    "INSERT INTO asset_customer_links VALUES"
                    + " (10, 1, NULL)");

            // All-empty filters: both customers come back, effective
            // name per kind, raw company column per kind, primary phone.
            String sql = WorkOrderViewService.customerSearchSql();
            try (var ps = c.prepareStatement(sql)) {
                for (int i = 1; i <= 18; i++) ps.setString(i, "");
                ps.setInt(19, 50);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(2L, rs.getLong(1),
                            "id DESC order on H2");
                    assertEquals("Pat Person", rs.getString(2),
                            "person effective name on H2");
                    assertEquals("", rs.getString(3),
                            "person Company Name cell blank on H2");
                    assertEquals("", rs.getString(6),
                            "no primary phone for the person on H2");
                    rs.next();
                    assertEquals(1L, rs.getLong(1));
                    assertEquals("R8F ACME", rs.getString(2),
                            "business effective name (company) on H2");
                    assertEquals("R8F ACME", rs.getString(3),
                            "business Company Name cell on H2");
                    assertEquals("555-0100", rs.getString(6),
                            "primary contact phone on H2");
                    assertFalse(rs.next(), "exactly the two fixtures");
                }
            }
            // Company LIKE path: typed string binds, one row only.
            try (var ps = c.prepareStatement(sql)) {
                for (int i = 1; i <= 18; i++) ps.setString(i, "");
                ps.setString(7, "%ACME%");
                ps.setString(8, "%ACME%");
                ps.setInt(19, 50);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(1L, rs.getLong(1),
                            "company filter keeps the business on H2");
                    assertFalse(rs.next());
                }
            }
            // Vehicle-EXISTS path (make filter + CURRENT_DATE): the
            // linked asset's manufacturer matches only customer 1.
            try (var ps = c.prepareStatement(sql)) {
                for (int i = 1; i <= 18; i++) ps.setString(i, "");
                ps.setString(15, "%PETERBILT%");
                ps.setString(16, "%PETERBILT%");
                ps.setInt(19, 50);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(1L, rs.getLong(1),
                            "vehicle make filter resolves through the"
                            + " asset link on H2");
                    assertFalse(rs.next());
                }
            }
        }
    }

    /** Round-8 wave F (errs-night-vm-wo-created-direct.png): the
     *  Check Mileage previous-reading UNION — the highest non-void
     *  reading of the asset in the serving shop across BOTH odometer
     *  columns — is shared SQL and must execute on the portable
     *  H2 MODE=MySQL dialect with typed binds. */
    @Test
    void checkMileagePreviousReadingSqlExecutesOnH2() throws Exception {
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE work_orders (asset_id BIGINT,"
                    + " shop_id BIGINT, odometer_in BIGINT,"
                    + " odometer_out BIGINT, deleted_at TIMESTAMP)");
            c.createStatement().execute(
                    "INSERT INTO work_orders VALUES"
                    + " (3, 363, 500, NULL, NULL),"      // open: in only
                    + " (3, 363, NULL, 900, NULL),"      // closed: out
                    + " (3, 363, 9999, NULL, CURRENT_TIMESTAMP)," // void
                    + " (3, 365, 77777, NULL, NULL)");   // other shop
            String sql = WorkOrderPageController.previousMileageSql();
            try (var ps = c.prepareStatement(sql)) {
                ps.setLong(1, 3L);
                ps.setLong(2, 363L);
                ps.setLong(3, 3L);
                ps.setLong(4, 363L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(900L, rs.getLong(1),
                            "UNION across in/out columns, shop-scoped,"
                            + " void excluded on H2");
                }
            }
            try (var ps = c.prepareStatement(sql)) {
                ps.setLong(1, 99L);
                ps.setLong(2, 363L);
                ps.setLong(3, 99L);
                ps.setLong(4, 363L);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(null, rs.getObject(1),
                            "reading-less asset stays NULL on H2");
                }
            }
        }
    }

    /** frmCustomerReports 1-1 remake: the shared population SQL (the
     *  legacy tblTempCustomerReports feed) and its seen/notseen date
     *  window are shared SQL — they must execute on the portable H2
     *  MODE=MySQL dialect with typed java.sql.Date binds (QA-OFFICE
     *  F2 shape: bounds computed in Java, plain col < ? binds). */
    @Test
    void customerReportPopulationSqlExecutesOnH2() throws Exception {
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE customers (customer_id BIGINT,"
                    + " company_name VARCHAR(200), first_name VARCHAR(100),"
                    + " last_name VARCHAR(100), customer_since DATE,"
                    + " customer_source VARCHAR(64), customer_type VARCHAR(40),"
                    + " created_at TIMESTAMP, deleted_at TIMESTAMP)");
            c.createStatement().execute(
                    "CREATE TABLE customer_contacts (contact_id BIGINT,"
                    + " customer_id BIGINT, phone VARCHAR(40),"
                    + " is_primary BOOLEAN)");
            c.createStatement().execute(
                    "CREATE TABLE customer_addresses (address_id BIGINT,"
                    + " customer_id BIGINT, address_kind VARCHAR(16),"
                    + " address_line1 VARCHAR(200), city VARCHAR(100),"
                    + " region VARCHAR(40), postal_code VARCHAR(20))");
            c.createStatement().execute(
                    "CREATE TABLE work_orders (work_order_id BIGINT,"
                    + " customer_id BIGINT, shop_id BIGINT,"
                    + " created_at TIMESTAMP)");
            c.createStatement().execute(
                    "INSERT INTO customers VALUES"
                    + " (1, 'ALPHA TRUCK', 'Ann', 'Alpha', NULL, 'Catalog',"
                    + " 'Retail', TIMESTAMP '2026-12-17 09:00:00', NULL),"
                    + " (2, 'BETA HAUL', 'Bob', 'Beta', DATE '2026-12-01',"
                    + " '', '', TIMESTAMP '2026-12-01 08:00:00', NULL),"
                    + " (3, 'GONE', NULL, NULL, NULL, NULL, NULL,"
                    + " TIMESTAMP '2026-01-01 08:00:00',"
                    + " TIMESTAMP '2026-06-01 08:00:00')");
            c.createStatement().execute(
                    "INSERT INTO customer_contacts VALUES"
                    + " (10, 1, '555-0100', TRUE)");
            c.createStatement().execute(
                    "INSERT INTO customer_addresses VALUES"
                    + " (20, 1, 'service', '10 SERVICE RD', 'SERVICEVILLE',"
                    + " 'TS', '11111'),"
                    + " (21, 1, 'billing', '20 BILLING WAY', 'BILLINGVILLE',"
                    + " 'TS', '22222')");
            c.createStatement().execute(
                    "INSERT INTO work_orders VALUES"
                    + " (30, 1, 7, TIMESTAMP '2026-12-10 10:00:00')");

            String base = CustomerReportSelectorService.populationBase();

            // Seen window [2026-12-01, 2026-12-17]: only customer 1
            // has shop-7 service inside the window; the billing address
            // + primary contact phone win over the service address.
            StringBuilder seenWhere = new StringBuilder();
            List<Object> seenArgs = new java.util.ArrayList<>();
            CustomerReportSelectorService.appendSeen(seenWhere,
                    seenArgs, java.time.LocalDate.of(2026, 12, 1),
                    java.time.LocalDate.of(2026, 12, 17), true);
            assertEquals(2, seenArgs.size(),
                    "seen window binds from + to+1day");
            try (var ps = c.prepareStatement("SELECT * FROM (" + base
                    + ") t WHERE 1 = 1" + seenWhere
                    + " ORDER BY t.companyName, t.custName, t.customerId"
                    + " LIMIT ?")) {
                ps.setInt(1, 7);
                ps.setDate(2, java.sql.Date.valueOf(
                        java.time.LocalDate.of(2026, 12, 1)));
                ps.setDate(3, java.sql.Date.valueOf(
                        java.time.LocalDate.of(2026, 12, 18)));
                ps.setInt(4, 100);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(1L, rs.getLong(1));
                    assertEquals("ALPHA TRUCK", rs.getString(2));
                    assertEquals("Ann Alpha", rs.getString(3));
                    assertEquals("20 BILLING WAY", rs.getString(4),
                            "billing-preferred address on H2");
                    assertEquals("BILLINGVILLE", rs.getString(5));
                    assertEquals("22222", rs.getString(7));
                    assertEquals("555-0100", rs.getString(8),
                            "primary contact phone on H2");
                    assertFalse(rs.next(),
                            "never-served customer 2 and the deleted"
                            + " customer 3 stay out of the seen window");
                }
            }

            // Not-seen window: never-served customer 2 is in, the
            // served customer 1 is out, the deleted customer stays out.
            StringBuilder notWhere = new StringBuilder();
            List<Object> notArgs = new java.util.ArrayList<>();
            CustomerReportSelectorService.appendSeen(notWhere, notArgs,
                    java.time.LocalDate.of(2026, 12, 1),
                    java.time.LocalDate.of(2026, 12, 17), false);
            assertEquals(2, notArgs.size(),
                    "not-seen window binds from + to+1day");
            try (var ps = c.prepareStatement("SELECT * FROM (" + base
                    + ") t WHERE 1 = 1" + notWhere
                    + " ORDER BY t.companyName, t.custName, t.customerId"
                    + " LIMIT ?")) {
                ps.setInt(1, 7);
                ps.setDate(2, java.sql.Date.valueOf(
                        java.time.LocalDate.of(2026, 12, 1)));
                ps.setDate(3, java.sql.Date.valueOf(
                        java.time.LocalDate.of(2026, 12, 18)));
                ps.setInt(4, 100);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(2L, rs.getLong(1),
                            "never-served customer in on H2");
                    assertEquals("BETA HAUL", rs.getString(2));
                    assertFalse(rs.next(),
                            "served customer 1 out, deleted customer 3 out");
                }
            }
        }
    }

    /** The AR payment history page SQL (shared filters + sort +
     *  LIMIT/OFFSET pagination) must execute on the portable H2
     *  dialect and keep the filter semantics. */
    @Test
    void arPaymentPageSqlExecutesOnH2() throws Exception {
        var columns = AccountingService.arPaymentColumns();
        var filter = ListGrid.filters(Map.of(
                "f_reference", "R", "f_receivedMin", "2026-12-01",
                "f_amountMax", "25.00"), columns);
        var sort = ListGrid.sort(Map.of("order", "received:desc"),
                columns, "received");
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE customer_payments (customer_payment_id"
                    + " BIGINT AUTO_INCREMENT PRIMARY KEY, shop_id BIGINT,"
                    + " customer_id BIGINT, payment_method VARCHAR(30),"
                    + " amount DECIMAL(19,2), received_at TIMESTAMP,"
                    + " reference VARCHAR(150))");
            c.createStatement().execute(
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_method, amount, received_at, reference)"
                    + " VALUES (7, 1, 'CHECK', 30.00,"
                    + " TIMESTAMP '2026-12-17 10:00:00', 'R1')");
            c.createStatement().execute(
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_method, amount, received_at, reference)"
                    + " VALUES (7, 1, 'CASH', 20.00,"
                    + " TIMESTAMP '2026-12-18 11:00:00', 'R2')");
            // count predicate: shares the page query's WHERE clause
            List<Object> args = new java.util.ArrayList<>();
            args.add(1L);
            args.addAll(filter.args());
            long count;
            try (var ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM customer_payments p"
                    + " WHERE p.customer_id = ?" + filter.sql())) {
                for (int i = 0; i < args.size(); i++)
                    ps.setObject(i + 1, args.get(i));
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    count = rs.getLong(1);
                }
            }
            assertEquals(1, count, "only R2 passes the amount cap");
            // page query: same predicate + ORDER BY + LIMIT/OFFSET
            args.add(10);
            args.add(0L);
            try (var ps = c.prepareStatement(
                    "SELECT p.customer_payment_id, p.payment_method,"
                    + " p.amount, COALESCE(CONCAT('', p.received_at), ''),"
                    + " COALESCE(p.reference, '') FROM customer_payments p"
                    + " WHERE p.customer_id = ?" + filter.sql()
                    + " ORDER BY " + ListGrid.orderBy(columns, sort,
                            "p.customer_payment_id DESC")
                    + " LIMIT ? OFFSET ?")) {
                for (int i = 0; i < args.size(); i++)
                    ps.setObject(i + 1, args.get(i));
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("R2", rs.getString(5));
                    assertEquals(20.00, rs.getBigDecimal(3).doubleValue(),
                            0.001, "R2 is the surviving page row");
                    assertFalse(rs.next());
                }
            }
        }
    }

    /** fx-portable-filter-audit F8: the GL API date-range guard
     *  (AccountingService.glEntries) binds the RAW string to the
     *  {@code (? = '' OR ...)} sentinel slot and the TYPED
     *  java.sql.Date to the comparison slot. Both shapes that occur
     *  in production must execute on the portable H2 MODE=MySQL
     *  dialect over a seeded row (a zero-row probe hides the F8
     *  divergence): empty sentinels keep every row — including the
     *  empty-string comparison-slot bind the service uses when the
     *  filter is absent — and typed bounds filter inclusively. */
    @Test
    void glDateRangeGuardBindShapeExecutesOnH2() throws Exception {
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE journal_entries (entry_date DATE)");
            c.createStatement().execute(
                    "INSERT INTO journal_entries VALUES"
                    + " (DATE '2026-12-17'), (DATE '2026-06-01')");
            String guard = " WHERE (? = '' OR entry_date >= ?)"
                    + " AND (? = '' OR entry_date <= ?)";
            // no filters: both sentinels empty, comparison slots bind
            // the empty strings the service binds — every row survives
            try (var ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM journal_entries" + guard)) {
                ps.setString(1, "");
                ps.setString(2, "");
                ps.setString(3, "");
                ps.setString(4, "");
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(2L, rs.getLong(1),
                            "empty sentinels keep every row on H2");
                }
            }
            // inclusive [2026-12-01, 2026-12-31] typed window: only
            // the December entry, both ends inclusive
            try (var ps = c.prepareStatement(
                    "SELECT entry_date FROM journal_entries" + guard)) {
                ps.setString(1, "2026-12-01");
                ps.setDate(2, java.sql.Date.valueOf(
                        java.time.LocalDate.of(2026, 12, 1)));
                ps.setString(3, "2026-12-31");
                ps.setDate(4, java.sql.Date.valueOf(
                        java.time.LocalDate.of(2026, 12, 31)));
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals("2026-12-17", rs.getString(1),
                            "inclusive typed window on H2");
                    assertFalse(rs.next(),
                            "the June entry stays outside the window");
                }
            }
        }
    }

    /** fx-employee-parity (0024): the Employee List name column now
     *  carries the middle initial and a City/State/Zip column joins
     *  it. CONCAT NULL-propagates on H2 exactly as on MySQL, so the
     *  middlename sits inside its own COALESCE — without that a bare
     *  CONCAT(first, ' ', middle, ' ', last) would blank every row
     *  without a middlename on BOTH profiles. The expressions are the
     *  module's own (listColumns), not a copy. */
    @Test
    void employeeGridNameAndCszExecuteOnH2() throws Exception {
        var byKey = new java.util.HashMap<String, String>();
        for (var col : EmployeesService.listColumns())
            byKey.put(col.key(), col.sql());
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE e (first_name VARCHAR(100),"
                    + " middle_name VARCHAR(20), last_name VARCHAR(100),"
                    + " city VARCHAR(50), state VARCHAR(10),"
                    + " zip VARCHAR(20))");
            c.createStatement().execute(
                    "INSERT INTO e VALUES ('JESSE', 'A', 'MCLEOD',"
                    + " 'Albany', 'Ga', '31721')");
            c.createStatement().execute(
                    "INSERT INTO e VALUES ('GIGI', NULL, 'MCLEOD',"
                    + " NULL, NULL, NULL)");
            try (var ps = c.prepareStatement(
                    "SELECT " + byKey.get("name") + ", "
                    + byKey.get("csz") + " FROM e")) {
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("JESSE A MCLEOD", rs.getString(1),
                            "the legacy Employee Name name shape");
                    assertEquals("Albany, Ga 31721", rs.getString(2),
                            "the legacy City, State, Zip column");
                    assertTrue(rs.next());
                    assertEquals("GIGI MCLEOD", rs.getString(1),
                            "a NULL middlename must not blank the name");
                    assertEquals("", rs.getString(2),
                            "an empty locality stays empty, not a comma");
                }
            }
        }
    }
}