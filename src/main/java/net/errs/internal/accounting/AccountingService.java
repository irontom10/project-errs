package net.errs.internal.accounting;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ListGrid;
import net.errs.engine.AccountMap;
import net.errs.engine.EngineHolder;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.engine.ar.ArService;
import net.errs.engine.gl.JournalPoster;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Service;

/** Read-side accounting views (AR aging, GL, chart, trial balance,
 *  statements, daily closing). Financial mutations go through the
 *  engine (ArService / DailyClosingService) only. */
@Service
public class AccountingService {

    private final DataSource ds;
    private final EngineHolder engines;

    public AccountingService(DataSource ds, EngineHolder engines) {
        this.ds = ds;
        this.engines = engines;
    }

    /** Edge money for the accounting write surface: parse (Boundary)
     *  then DECIMAL(19,2) width-check (Money.fitWidth) — every amount
     *  column behind these mutations (customer_payments.amount,
     *  customer_payment_allocations.amount, journal_lines
     *  debit/credit) is DECIMAL(19,2): 17 integer digits max. An
     *  over-width value used to surface as MySQL 1264 -> Invariant
     *  500 (QA F4, fx-probe-accounting-writes). Exactly-at-width
     *  stays accepted (QA-3 contract). */
    public static BigDecimal amount(Object v, String field) {
        return Money.fitWidth(Boundary.money(v, field), 19, 2, field);
    }

    /** QA F4: TEXT-column byte cap — utf8mb4 counts BYTES, not
     *  characters (a char-count cap still lets CJK through to a 1406
     *  Invariant 500; mirrors PurchasingService.capText). */
    private static void capBytes(String s, int maxBytes, String field) {
        if (s != null && s.getBytes(
                java.nio.charset.StandardCharsets.UTF_8).length
                > maxBytes) {
            throw new ErrsException.Validation(
                    field + " too long (max " + maxBytes + " bytes)");
        }
    }

    /** QA F4: VARCHAR(n) character cap. */
    private static void capChars(String s, int maxChars, String field) {
        if (s != null && s.length() > maxChars) {
            throw new ErrsException.Validation(
                    field + " too long (max " + maxChars + " characters)");
        }
    }

    /** AR list: every customer with the engine-owned balance. */
    public List<Map<String, Object>> arList() {
        return arList(null);
    }

    /** AR customer list; q filters by name fragment only (legacy
     *  frmARCustomerSearch dialog: find the customer whose AR detail
     *  to open). The primary key is a routing value, never a search
     *  key (identifier rule). */
    public List<Map<String, Object>> arList(String q) {
        return engines.engine().readTx(conn -> {
            String sql = "SELECT customer_id,"
                    + " TRIM(CONCAT(COALESCE(company_name, ''), ' ',"
                    + " COALESCE(first_name, ''), ' ',"
                    + " COALESCE(last_name, ''))), COALESCE(credit_limit,"
                    + " 0), tax_exempt FROM customers"
                    + " WHERE deleted_at IS NULL";
            List<Object> params = new java.util.ArrayList<>();
            if (q != null && !q.isBlank()) {
                sql += " AND (company_name LIKE ? OR first_name LIKE ?"
                        + " OR last_name LIKE ?)";
                String like = "%" + q.trim() + "%";
                params.add(like);
                params.add(like);
                params.add(like);
            }
            sql += " ORDER BY customer_id";
            List<Map<String, Object>> rows = EngineDb.queryList(conn,
                    sql,
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("name", rs.getString(2).trim());
                        m.put("creditLimit", rs.getBigDecimal(3));
                        m.put("taxExempt", rs.getBoolean(4));
                        return m;
                    }, params.toArray());
            for (Map<String, Object> r : rows) {
                BigDecimal bal = engines.engine().ar()
                        .customerBalance(conn, (Long) r.get("id"));
                r.put("balance", bal);
            }
            return rows;
        });
    }

    /** AR detail for one customer: invoices with remaining balance,
     *  payments and their allocations. */
    public Map<String, Object> arDetail(long customerId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> head = new LinkedHashMap<>();
            head.put("customerId", customerId);
            head.put("customerName", EngineDb.querySingle(conn,
                    "SELECT COALESCE(NULLIF(company_name, ''), TRIM("
                    + "CONCAT(COALESCE(first_name, ''), ' ', "
                    + "COALESCE(last_name, ''))))"
                    + " FROM customers WHERE customer_id = ?",
                    rs -> rs.getString(1), customerId));
            head.put("balance", engines.engine().ar()
                    .customerBalance(conn, customerId));
            head.put("homePhone", EngineDb.querySingle(conn,
                    "SELECT COALESCE(phone, '') FROM customer_contacts"
                    + " WHERE customer_id = ? AND is_primary = TRUE"
                    + " LIMIT 1", rs -> rs.getString(1), customerId));
            head.put("creditLimit", EngineDb.querySingle(conn,
                    "SELECT COALESCE(CONCAT('', credit_limit), '') FROM customers"
                    + " WHERE customer_id = ?", rs -> rs.getString(1),
                    customerId));
            head.put("invoices", EngineDb.queryList(conn,
                    "SELECT i.invoice_id, i.invoice_number, i.status,"
                    + " COALESCE(CONCAT('', i.issued_on), ''), i.total_amount,"
                    + " COALESCE((SELECT SUM(a.amount)"
                    + " FROM customer_payment_allocations a"
                    + " WHERE a.invoice_id = i.invoice_id), 0)"
                    + " FROM invoices i WHERE i.customer_id = ?"
                    + " AND i.status IN ('issued', 'paid') ORDER BY"
                    + " i.invoice_id DESC",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("issued", rs.getString(4));
                        String iss = rs.getString(4);
                        m.put("issuedFmt", iss != null && iss.length() == 10
                                ? java.time.LocalDate.parse(iss).format(
                                    java.time.format.DateTimeFormatter
                                        .ofPattern("M/d/yyyy"))
                                : iss);
                        m.put("total", rs.getBigDecimal(5));
                        m.put("paid", rs.getBigDecimal(6));
                        m.put("due", rs.getBigDecimal(5)
                                .subtract(rs.getBigDecimal(6)));
                        return m;
                    }, customerId));
            head.put("payments", EngineDb.queryList(conn,
                    "SELECT p.customer_payment_id, p.payment_method,"
                    + " p.amount, COALESCE(CONCAT('', p.received_at), ''),"
                    + " COALESCE(p.reference, '') FROM customer_payments p"
                    + " WHERE p.customer_id = ? ORDER BY"
                    + " p.customer_payment_id DESC",
                    AccountingService::mapPaymentRow, customerId));
            return head;
        });
    }

    private static Map<String, Object> mapPaymentRow(
            java.sql.ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong(1));
        m.put("method", rs.getString(2));
        m.put("amount", rs.getBigDecimal(3));
        m.put("received", rs.getString(4));
        m.put("ref", rs.getString(5));
        return m;
    }

    /** Shared ListGrid columns for the AR payment history (Method /
     *  Reference / Received / Amount). The primary key stays a tie
     *  breaker only (identifier rule). */
    public static List<ListGrid.Column> arPaymentColumns() {
        return List.of(
                new ListGrid.Column("method", "Method", "text",
                        "p.payment_method"),
                new ListGrid.Column("reference", "Reference", "text",
                        "COALESCE(p.reference, '')"),
                new ListGrid.Column("received", "Received", "date",
                        "p.received_at"),
                new ListGrid.Column("amount", "Amount", "number",
                        "p.amount"));
    }

    /** Seed a legacy default direction (newest first) into the form
     *  when the request carries no sort — the plain ListGrid fallback
     *  (always ascending) cannot express it. Mirrors the AP module. */
    static Map<String, String> defaultSort(Map<String, String> form,
                                           String value) {
        if (form.containsKey("order") || form.containsKey("sort")) {
            return form;
        }
        Map<String, String> seeded = new LinkedHashMap<>(form);
        seeded.put("order", value);
        return seeded;
    }

    /** One page of a customer's payment history, newest first by
     *  default. The shared ListGrid filters/sort feed ONE predicate
     *  shared by the count and the page query (same pattern as the
     *  AP payments grid). Portable-safe: LIMIT ? OFFSET ? and the
     *  plain `col < ?` upper bound both stores accept. */
    public ListGrid.Page<Map<String, Object>> arPaymentPage(
            long customerId, int page, int size,
            Map<String, String> form) {
        var columns = arPaymentColumns();
        var sort = ListGrid.sort(defaultSort(form, "received:desc"),
                columns, "received");
        var filter = ListGrid.filters(form, columns);
        int sz = ListGrid.size(size);
        return engines.engine().readTx(conn -> {
            List<Object> args = new ArrayList<>();
            args.add(customerId);
            args.addAll(filter.args());
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM customer_payments p"
                    + " WHERE p.customer_id = ?" + filter.sql(),
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int p = ListGrid.page(page, total, sz);
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(sz);
            pageArgs.add((long) Math.max(0, p - 1) * sz);
            List<Map<String, Object>> items = EngineDb.queryList(conn,
                    "SELECT p.customer_payment_id, p.payment_method,"
                    + " p.amount, COALESCE(CONCAT('', p.received_at), ''),"
                    + " COALESCE(p.reference, '') FROM customer_payments p"
                    + " WHERE p.customer_id = ?" + filter.sql()
                    + " ORDER BY " + ListGrid.orderBy(columns, sort,
                            "p.customer_payment_id DESC")
                    + " LIMIT ? OFFSET ?",
                    AccountingService::mapPaymentRow,
                    pageArgs.toArray());
            return new ListGrid.Page<>(items, total, p, sz);
        });
    }

    /** AR aging buckets over issued invoices (due = total - allocated). */
    public List<Map<String, Object>> aging() {
        return engines.engine().readTx(conn -> {
            List<Map<String, Object>> rows = EngineDb.queryList(conn,
                    "SELECT i.customer_id,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))), i.invoice_id,"
                    + " i.invoice_number, COALESCE(CONCAT('', i.issued_on), ''),"
                    + " i.total_amount,"
                    + " COALESCE((SELECT SUM(a.amount)"
                    + " FROM customer_payment_allocations a"
                    + " WHERE a.invoice_id = i.invoice_id), 0)"
                    + " FROM invoices i JOIN customers c"
                    + " ON c.customer_id = i.customer_id"
                    + " WHERE i.status = 'issued' ORDER BY i.customer_id,"
                    + " i.issued_on",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("custId", rs.getLong(1));
                        m.put("customer", rs.getString(2).trim());
                        m.put("invoiceId", rs.getLong(3));
                        m.put("number", rs.getString(4));
                        m.put("issued", rs.getString(5));
                        m.put("total", rs.getBigDecimal(6));
                        m.put("paid", rs.getBigDecimal(7));
                        return m;
                    });
            LocalDate today = LocalDate.now();
            for (Map<String, Object> r : rows) {
                BigDecimal due = ((BigDecimal) r.get("total"))
                        .subtract((BigDecimal) r.get("paid"));
                r.put("due", due);
                r.put("bucket", bucket(daysBetween(r.get("issued"), today)));
            }
            return rows;
        });
    }

    private static long daysBetween(Object issued, LocalDate today) {
        if (issued == null || issued.toString().isBlank()) {
            return 0;
        }
        return java.time.temporal.ChronoUnit.DAYS.between(
                LocalDate.parse(issued.toString()), today);
    }

    private static String bucket(long days) {
        if (days <= 30) {
            return "0-30";
        }
        if (days <= 60) {
            return "31-60";
        }
        if (days <= 90) {
            return "61-90";
        }
        return "90+";
    }

    /** GL entries in a date range (optionally filtered by account:
     *  entries with at least one line on the account).
     *
     *  <p>fx-portable-filter-audit F8: from/to are validated at the
     *  edge (Boundary -> labelled 400 on garbage) and the RAW strings
     *  bind the {@code (? = '' OR ...)} sentinel slots while the typed
     *  dates bind the comparison slots. The raw strings used to bind
     *  the DATE slots directly — MySQL coerced garbage silently (empty
     *  result), H2 threw a per-row conversion error (Invariant 500).
     *  One 400 contract on both profiles. The inverted-range check is
     *  the same edge contract the GL page path already enforces
     *  (glGridPage -> Boundary.dateRange, QA-OFFICE F1): an impossible
     *  period is a 400, never a silently empty page. */
    public List<Map<String, Object>> glEntries(String from, String to,
                                               Long accountId) {
        String fromRaw = from == null ? "" : from.trim();
        String toRaw = to == null ? "" : to.trim();
        LocalDate f = fromRaw.isEmpty() ? null
                : Boundary.date(fromRaw, "from");
        LocalDate t = toRaw.isEmpty() ? null
                : Boundary.date(toRaw, "to");
        Boundary.dateRange(f, t);
        return engines.engine().readTx(conn -> {
            String sql = "SELECT j.journal_entry_id, j.entry_number,"
                    + " j.entry_date, COALESCE(j.description, ''),"
                    + " COALESCE(j.source_kind, ''),"
                    + " COALESCE(j.source_reference, ''), j.status,"
                    + " (SELECT SUM(l.debit) - SUM(l.credit)"
                    + " FROM journal_lines l WHERE l.journal_entry_id ="
                    + " j.journal_entry_id) FROM journal_entries j"
                    + " WHERE j.shop_id = ?"
                    + " AND (? = '' OR j.entry_date >= ?)"
                    + " AND (? = '' OR j.entry_date <= ?)"
                    + " AND (? IS NULL OR EXISTS (SELECT 1"
                    + " FROM journal_lines l2 WHERE l2.journal_entry_id ="
                    + " j.journal_entry_id AND l2.ledger_account_id = ?))"
                    + " ORDER BY j.entry_date, j.journal_entry_id";
            List<Map<String, Object>> rows = EngineDb.queryList(conn, sql,
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("date", rs.getString(3));
                        m.put("desc", rs.getString(4));
                        m.put("kind", rs.getString(5));
                        m.put("ref", rs.getString(6));
                        m.put("status", rs.getString(7));
                        m.put("net", rs.getBigDecimal(8));
                        return m;
                    }, engines.engine().config().shopId(),
                    fromRaw, f == null ? "" : java.sql.Date.valueOf(f),
                    toRaw, t == null ? "" : java.sql.Date.valueOf(t),
                    accountId, accountId);
            return rows;
        });
    }

    public Map<String, Object> glEntry(long entryId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> head = EngineDb.querySingle(conn,
                    "SELECT j.journal_entry_id, j.entry_number,"
                    + " j.entry_date, COALESCE(j.description, ''),"
                    + " COALESCE(j.source_kind, ''),"
                    + " COALESCE(j.source_reference, ''), j.status,"
                    + " j.reverses_journal_entry_id FROM journal_entries j"
                    + " WHERE j.journal_entry_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("date", rs.getString(3));
                        m.put("desc", rs.getString(4));
                        m.put("kind", rs.getString(5));
                        m.put("ref", rs.getString(6));
                        m.put("status", rs.getString(7));
                        m.put("reverses", rs.getObject(8));
                        return m;
                    }, entryId);
            if (head == null) {
                throw new ErrsException.NotFound(
                        "journal entry not found: " + entryId);
            }
            head.put("lines", EngineDb.queryList(conn,
                    "SELECT l.line_number, a.account_code, a.name,"
                    + " l.debit, l.credit, COALESCE(l.description, '')"
                    + " FROM journal_lines l JOIN ledger_accounts a"
                    + " ON a.ledger_account_id = l.ledger_account_id"
                    + " WHERE l.journal_entry_id = ? ORDER BY l.line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("line", rs.getInt(1));
                        m.put("code", rs.getString(2));
                        m.put("name", rs.getString(3));
                        m.put("debit", rs.getBigDecimal(4));
                        m.put("credit", rs.getBigDecimal(5));
                        m.put("desc", rs.getString(6));
                        return m;
                    }, entryId));
            return head;
        });
    }

    /** Chart of accounts with posted balances. */
    public List<Map<String, Object>> chart() {
        return engines.engine().readTx(conn -> {
            return EngineDb.queryList(conn,
                    "SELECT a.ledger_account_id, a.account_code, a.name,"
                    + " a.account_type, a.active,"
                    + " COALESCE((SELECT SUM(l.debit) - SUM(l.credit)"
                    + " FROM journal_lines l WHERE l.ledger_account_id ="
                    + " a.ledger_account_id), 0)"
                    + " FROM ledger_accounts a WHERE a.shop_id = ?"
                    + " ORDER BY a.account_code",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("code", rs.getString(2));
                        m.put("name", rs.getString(3));
                        m.put("type", rs.getString(4));
                        m.put("active", rs.getBoolean(5));
                        m.put("balance", rs.getBigDecimal(6));
                        return m;
                    }, engines.engine().config().shopId());
        });
    }

    /** Trial balance over a date range (engine-computed). */
    public List<Map<String, Object>> trialBalance(String from, String to) {
        LocalDate fd = Boundary.date(from, "from");
        LocalDate td = Boundary.date(to, "to");
        Boundary.dateRange(fd, td);
        LocalDate f = fd == null ? LocalDate.of(1900, 1, 1) : fd;
        LocalDate t = td == null ? LocalDate.now() : td;
        return engines.engine().readTx(conn -> {
            List<Map<String, Object>> out = new ArrayList<>();
            for (var tot : engines.engine().closing().trialBalance(f, t, false)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", tot.accountCode());
                m.put("name", tot.accountName());
                m.put("debit", tot.debit());
                m.put("credit", tot.credit());
                out.add(m);
            }
            return out;
        });
    }

    /** Customer statement: invoices + payments in date order. */
    public Map<String, Object> statement(long customerId) {
        return arDetail(customerId);
    }

    /** Daily closing summary for a date (engine-computed). */
    public Map<String, Object> closing(LocalDate date) {
        return engines.engine().readTx(conn -> {
            var summary = engines.engine().closing().summarize(date);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", summary.date());
            m.put("woCompleted", summary.woCompletedCount());
            m.put("woTotal", summary.woCompletedTotal());
            m.put("invoicesIssued", summary.invoicesIssued());
            m.put("paymentsReceived", summary.paymentsReceived());
            m.put("paymentsTotal", summary.paymentsTotal());
            m.put("journalEntries", summary.journalEntriesPosted());
            m.put("debits", summary.journalDebits());
            m.put("credits", summary.journalCredits());
            m.put("balanced", summary.balanced());
            return m;
        });
    }

    // ---- shared list grid ------------------------------------------

    /** Invoice-level allocations for the aging grid; the same module
     *  derivation the AR detail invoice query uses (the engine keeps
     *  the customer-level balance). */
    private static final String ALLOCATED_AR =
            "COALESCE((SELECT SUM(a.amount)"
            + " FROM customer_payment_allocations a"
            + " WHERE a.invoice_id = i.invoice_id), 0)";

    /** SQL mirror of {@link #bucket(long)} boundaries (30/60/90 days);
     *  a NULL issued date ages as zero days, matching daysBetween().
     *  Keep both sides in step when the boundaries change. TIMESTAMPDIFF
     *  (not DATEDIFF(d1, d2), which H2 rejects — QA-OFFICE F3); the
     *  DATE() wrap matches the AR report families' spelling. */
    private static final String AGING_BUCKET =
            "CASE WHEN i.issued_on IS NULL THEN '0-30'"
            + " WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE()) <= 30 THEN '0-30'"
            + " WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE()) <= 60 THEN '31-60'"
            + " WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE()) <= 90 THEN '61-90'"
            + " ELSE '90+' END";

    /** Shared list grid columns for the AR customer list and the
     *  customer statements page. The Balance column is the engine's
     *  trusted SQL expression ({@link ArService#customerBalanceSql}),
     *  so it sorts/filters over the whole list and agrees with
     *  {@link ArService#customerBalance} (the grid tests assert the
     *  agreement; lists-r3 integrator pass closes the office lane's
     *  BLOCKED #1). Primary keys stay routing values only. */
    public List<ListGrid.Column> customerColumns() {
        long shopId = engines.engine().config().shopId();
        return List.of(
                new ListGrid.Column("name", "Customer", "text",
                        "TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                        + " COALESCE(c.first_name, ''), ' ',"
                        + " COALESCE(c.last_name, '')))"),
                new ListGrid.Column("creditLimit", "Credit Limit", "number",
                        "c.credit_limit"),
                new ListGrid.Column("taxExempt", "Tax exempt", "text",
                        "CASE WHEN c.tax_exempt THEN 'Y' ELSE 'N' END"),
                new ListGrid.Column("balance", "Balance", "number",
                        ArService.customerBalanceSql("c.customer_id",
                                shopId)));
    }

    private static Map<String, Object> mapCustomerRow(
            java.sql.ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong(1));
        m.put("name", rs.getString(2).trim());
        m.put("creditLimit", rs.getBigDecimal(3));
        m.put("taxExempt", rs.getBoolean(4));
        m.put("balance", rs.getBigDecimal(5));
        return m;
    }

    /** One page of customers for the AR list and statements pages.
     *  q (legacy frmARCustomerSearch) searches company and name
     *  parts — not the primary key (identifier rule); q and the
     *  column filters feed ONE predicate shared by the count and the
     *  row query; sorting applies before LIMIT with the customer id
     *  as the unique tie breaker. Customers are global (no shop_id
     *  column), matching the customer maintenance list; the Balance
     *  column's subqueries carry the shop scope. Page is
     *  1-based. */
    public ListGrid.Page<Map<String, Object>> customerGridPage(
            String q, int page, int size, Map<String, String> form) {
        return customerGridPage(q, page, size, form, "name");
    }

    /** defaultSort: the grid's opening sort as a "key:dir" fallback
     *  (AR opens balance:desc — biggest receivable first, Jesse Dec
     *  17); the four-arg overload keeps the historical name default
     *  for the statements list. */
    public ListGrid.Page<Map<String, Object>> customerGridPage(
            String q, int page, int size, Map<String, String> form,
            String defaultSort) {
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = customerColumns();
        var sort = ListGrid.sort(form, columns, defaultSort);
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "c.customer_id");
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String predicate = " WHERE c.deleted_at IS NULL"
                + " AND (COALESCE(c.company_name, '') LIKE ? ESCAPE '!'"
                + " OR COALESCE(c.first_name, '') LIKE ? ESCAPE '!'"
                + " OR COALESCE(c.last_name, '') LIKE ? ESCAPE '!')"
                + filters.sql();
        List<Object> args = new ArrayList<>(List.of(like, like, like));
        args.addAll(filters.args());
        String base = " FROM customers c" + predicate;
        long shopId = engines.engine().config().shopId();
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    "SELECT c.customer_id,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))),"
                    + " c.credit_limit, c.tax_exempt,"
                    + " " + ArService.customerBalanceSql("c.customer_id",
                            shopId) + base
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    AccountingService::mapCustomerRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** Shared list grid columns for the AR aging page. Due and bucket
     *  are SQL expressions over the same allocation derivation, so
     *  they sort and filter over the whole list, not the loaded page. */
    public static List<ListGrid.Column> agingColumns() {
        return List.of(
                new ListGrid.Column("customer", "Customer", "text",
                        "TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                        + " COALESCE(c.first_name, ''), ' ',"
                        + " COALESCE(c.last_name, '')))"),
                new ListGrid.Column("number", "Invoice #", "text",
                        "i.invoice_number"),
                new ListGrid.Column("issued", "Issued", "date",
                        "i.issued_on"),
                new ListGrid.Column("total", "Total", "number",
                        "i.total_amount"),
                new ListGrid.Column("paid", "Paid", "number",
                        ALLOCATED_AR),
                new ListGrid.Column("due", "Due", "number",
                        "i.total_amount - " + ALLOCATED_AR),
                new ListGrid.Column("bucket", "Bucket", "text",
                        AGING_BUCKET));
    }

    private static Map<String, Object> mapAgingRow(
            java.sql.ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("custId", rs.getLong(1));
        m.put("customer", rs.getString(2).trim());
        m.put("invoiceId", rs.getLong(3));
        m.put("number", rs.getString(4));
        m.put("issued", rs.getString(5));
        m.put("total", rs.getBigDecimal(6));
        m.put("paid", rs.getBigDecimal(7));
        m.put("due", rs.getBigDecimal(8));
        m.put("bucket", rs.getString(9));
        return m;
    }

    /** One page of open charges for the aging page. Shop-scoped on
     *  the invoice (the legacy read was unscoped); the shared pager
     *  replaces the legacy 500-row truncation hint. q-less: column
     *  filters feed ONE predicate shared by count and rows; sorting
     *  applies before LIMIT with the invoice id as the tie breaker.
     *  Page is 1-based. */
    public ListGrid.Page<Map<String, Object>> agingGridPage(
            int page, int size, Map<String, String> form) {
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = agingColumns();
        var sort = ListGrid.sort(form, columns, "customer");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "i.invoice_id");
        List<Object> args = new ArrayList<>(List.of(
                engines.engine().config().shopId()));
        args.addAll(filters.args());
        String base = " FROM invoices i JOIN customers c"
                + " ON c.customer_id = i.customer_id"
                + " WHERE i.shop_id = ? AND i.status = 'issued'"
                + filters.sql();
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    "SELECT i.customer_id,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))),"
                    + " i.invoice_id, i.invoice_number,"
                    + " COALESCE(CONCAT('', i.issued_on), ''),"
                    + " i.total_amount, " + ALLOCATED_AR + ","
                    + " i.total_amount - " + ALLOCATED_AR + ","
                    + " " + AGING_BUCKET + base
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    AccountingService::mapAgingRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** Shared list grid columns for the GL transactions page. Net is
     *  the entry's posted line sum (debit - credit); an entry without
     *  lines nets to zero, the domain's defined empty total. */
    public static List<ListGrid.Column> glColumns() {
        return List.of(
                new ListGrid.Column("number", "Entry #", "text",
                        "j.entry_number"),
                new ListGrid.Column("date", "Date", "date",
                        "j.entry_date"),
                new ListGrid.Column("desc", "Description", "text",
                        "COALESCE(j.description, '')"),
                new ListGrid.Column("kind", "Source", "text",
                        "COALESCE(j.source_kind, '')"),
                new ListGrid.Column("ref", "Reference", "text",
                        "COALESCE(j.source_reference, '')"),
                new ListGrid.Column("status", "Status", "text",
                        "j.status"),
                new ListGrid.Column("net", "Net (D-C)", "number",
                        "(SELECT COALESCE(SUM(l.debit) - SUM(l.credit), 0)"
                        + " FROM journal_lines l WHERE l.journal_entry_id ="
                        + " j.journal_entry_id)"));
    }

    private static Map<String, Object> mapGlRow(java.sql.ResultSet rs)
            throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong(1));
        m.put("number", rs.getString(2));
        m.put("date", rs.getString(3));
        m.put("desc", rs.getString(4));
        m.put("kind", rs.getString(5));
        m.put("ref", rs.getString(6));
        m.put("status", rs.getString(7));
        m.put("net", rs.getBigDecimal(8));
        return m;
    }

    /** One page of GL entries in an inclusive date range. The from/to
     *  range and the column filters feed ONE shop-scoped predicate
     *  shared by the count and the row query; sorting applies before
     *  LIMIT with the entry id as the tie breaker. Page is 1-based. */
    public ListGrid.Page<Map<String, Object>> glGridPage(
            LocalDate from, LocalDate to, int page, int size,
            Map<String, String> form) {
        Boundary.dateRange(from, to);
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = glColumns();
        var sort = ListGrid.sort(form, columns, "date");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "j.journal_entry_id");
        StringBuilder predicate = new StringBuilder(" WHERE j.shop_id = ?");
        List<Object> args = new ArrayList<>(List.of(
                engines.engine().config().shopId()));
        if (from != null) {
            predicate.append(" AND j.entry_date >= ?");
            args.add(from);
        }
        if (to != null) {
            predicate.append(" AND j.entry_date <= ?");
            args.add(to);
        }
        args.addAll(filters.args());
        String base = " FROM journal_entries j" + predicate
                + filters.sql();
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    "SELECT j.journal_entry_id, j.entry_number,"
                    + " j.entry_date, COALESCE(j.description, ''),"
                    + " COALESCE(j.source_kind, ''),"
                    + " COALESCE(j.source_reference, ''), j.status,"
                    + " (SELECT COALESCE(SUM(l.debit) - SUM(l.credit), 0)"
                    + " FROM journal_lines l WHERE l.journal_entry_id ="
                    + " j.journal_entry_id)" + base
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    AccountingService::mapGlRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** Shared list grid columns for the chart of accounts. Balance is
     *  the account's posted line sum (debit - credit); accounts
     *  without posted lines balance to zero. */
    public static List<ListGrid.Column> chartColumns() {
        return List.of(
                new ListGrid.Column("code", "Code", "text",
                        "a.account_code"),
                new ListGrid.Column("name", "Name", "text", "a.name"),
                new ListGrid.Column("type", "Type", "text",
                        "a.account_type"),
                new ListGrid.Column("active", "Active", "text",
                        "CASE WHEN a.active THEN 'Y' ELSE 'N' END"),
                new ListGrid.Column("balance", "Balance", "number",
                        "COALESCE((SELECT SUM(l.debit) - SUM(l.credit)"
                        + " FROM journal_lines l WHERE l.ledger_account_id ="
                        + " a.ledger_account_id), 0)"));
    }

    private static Map<String, Object> mapChartRow(
            java.sql.ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong(1));
        m.put("code", rs.getString(2));
        m.put("name", rs.getString(3));
        m.put("type", rs.getString(4));
        m.put("active", rs.getBoolean(5));
        m.put("balance", rs.getBigDecimal(6));
        return m;
    }

    /** One page of the chart of accounts, shop-scoped. Column filters
     *  feed ONE predicate shared by the count and the row query;
     *  sorting applies before LIMIT with the account id as the tie
     *  breaker. Page is 1-based. */
    public ListGrid.Page<Map<String, Object>> chartGridPage(
            int page, int size, Map<String, String> form) {
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = chartColumns();
        var sort = ListGrid.sort(form, columns, "code");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "a.ledger_account_id");
        List<Object> args = new ArrayList<>(List.of(
                engines.engine().config().shopId()));
        args.addAll(filters.args());
        String base = " FROM ledger_accounts a WHERE a.shop_id = ?"
                + filters.sql();
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    "SELECT a.ledger_account_id, a.account_code, a.name,"
                    + " a.account_type, a.active,"
                    + " COALESCE((SELECT SUM(l.debit) - SUM(l.credit)"
                    + " FROM journal_lines l WHERE l.ledger_account_id ="
                    + " a.ledger_account_id), 0)" + base
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    AccountingService::mapChartRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    // ---- Chart of accounts maintenance (legacy "Update Chart of
    // Accounts" + frmGLzChartofAccountsEdit dialog; corpus 16748+) ----

    /** The legacy account types (tblGLChartofAccountTypes). ERRS keeps
     *  the same five and adds asset as a first-class type (legacy
     *  parked inventory cost in Checking — kb/08 §5.4 correction). */
    public static final List<String> ACCOUNT_TYPES = List.of(
            "asset", "liability", "equity", "revenue", "expense");

    /** Parent choices for the edit dialog: the served shop's accounts,
     *  ordered by code (legacy cboAcct* bound tblGLChartofAccounts). */
    public List<Map<String, Object>> parentOptions() {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT a.ledger_account_id, a.account_code, a.name"
                + " FROM ledger_accounts a WHERE a.shop_id = ?"
                + " ORDER BY a.account_code",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("code", rs.getString(2));
                    m.put("name", rs.getString(3));
                    return m;
                }, engines.engine().config().shopId()));
    }

    /** One account for the edit dialog; null when the id is not the
     *  served shop's (shop isolation). */
    public Map<String, Object> accountForEdit(long id) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> m = EngineDb.queryRow(conn,
                    "SELECT a.ledger_account_id, a.account_code, a.name,"
                    + " a.account_type, a.active, a.parent_account_id"
                    + " FROM ledger_accounts a WHERE a.shop_id = ?"
                    + " AND a.ledger_account_id = ?",
                    engines.engine().config().shopId(), id);
            if (m == null) return null;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", m.get("ledger_account_id"));
            out.put("code", m.get("account_code"));
            out.put("name", m.get("name"));
            out.put("type", m.get("account_type"));
            out.put("active", m.get("active"));
            out.put("parentId", m.get("parent_account_id"));
            return out;
        });
    }

    /**
     * Create or update one chart-of-accounts row. Validation mirrors
     * the legacy dialog fields: code + name required (column widths
     * 40/200), type from the legacy set, optional parent within the
     * served shop with a cycle guard. Duplicate code within the shop
     * is a {@link ErrsException.Duplicate}; a foreign-shop or missing
     * parent is a {@link ErrsException.Validation}.
     *
     * <p>Legacy dialog fields with NO ERRS column (lane owns no
     * migrations): Beginning Balance, Group Sequence, Group Type —
     * recorded in PARITY-ACCOUNTING.md.
     *
     * @return ledger_account_id
     */
    public long saveAccount(Long id, String code, String name,
                            String type, Long parentId, boolean active) {
        String c = code == null ? "" : code.trim();
        String n = name == null ? "" : name.trim();
        String t = type == null ? "" : type.trim();
        if (c.isEmpty()) {
            throw new ErrsException.Validation("account code required");
        }
        if (c.length() > 40) {
            throw new ErrsException.Validation(
                    "account code exceeds 40 characters");
        }
        if (n.isEmpty()) {
            throw new ErrsException.Validation("account name required");
        }
        if (n.length() > 200) {
            throw new ErrsException.Validation(
                    "account name exceeds 200 characters");
        }
        if (!ACCOUNT_TYPES.contains(t)) {
            throw new ErrsException.Validation(
                    "account type must be one of " + ACCOUNT_TYPES);
        }
        long shopId = engines.engine().config().shopId();
        return engines.engine().readTx(conn -> {
            Long parent = null;
            if (parentId != null && parentId != 0) {
                parent = requireParent(conn, shopId, parentId, id);
            }
            Long dup = EngineDb.querySingle(conn,
                    "SELECT ledger_account_id FROM ledger_accounts"
                    + " WHERE shop_id = ? AND account_code = ?"
                    + " AND (ledger_account_id <> ? OR ? IS NULL)",
                    rs -> rs.getLong(1), shopId, c, id, id);
            if (dup != null) {
                throw new ErrsException.Duplicate(
                        "account code already in use: " + c);
            }
            if (id == null) {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO ledger_accounts (shop_id,"
                        + " account_code, name, account_type,"
                        + " parent_account_id, active)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                        shopId, c, n, t, parent, active);
            }
            Map<String, Object> existing = EngineDb.queryRow(conn,
                    "SELECT ledger_account_id FROM ledger_accounts"
                    + " WHERE shop_id = ? AND ledger_account_id = ?",
                    shopId, id);
            if (existing == null) {
                throw new ErrsException.NotFound(
                        "account " + id + " not in the served shop");
            }
            EngineDb.exec(conn,
                    "UPDATE ledger_accounts SET account_code = ?,"
                    + " name = ?, account_type = ?, parent_account_id = ?,"
                    + " active = ? WHERE shop_id = ?"
                    + " AND ledger_account_id = ?",
                    c, n, t, parent, active, shopId, id);
            return id;
        });
    }

    /** Parent must exist in the served shop, not be the account
     *  itself, and not sit above it in the existing chain (cycle
     *  guard; the legacy model was flat so cycles could not occur). */
    private static Long requireParent(Connection conn, long shopId,
                                      long parentId, Long selfId)
            throws SQLException {
        long self = selfId == null ? 0 : selfId;
        long seen = parentId;
        int hops = 0;
        while (seen != 0) {
            if (seen == self) {
                throw new ErrsException.Validation(
                        "an account cannot be its own parent");
            }
            Map<String, Object> row = EngineDb.queryRow(conn,
                    "SELECT parent_account_id FROM ledger_accounts"
                    + " WHERE shop_id = ? AND ledger_account_id = ?",
                    shopId, seen);
            if (row == null) {
                throw new ErrsException.Validation(
                        "parent account " + seen
                        + " is not in the served shop");
            }
            if (++hops > 20) {
                throw new ErrsException.Invariant(
                        "account parent chain too deep");
            }
            Object next = row.get("parent_account_id");
            seen = next == null ? 0 : ((Number) next).longValue();
        }
        return parentId;
    }

    // ---- Work Order GL Account Setup (legacy frmMCIAcct /
    // tblMCIAcct, corpus 16593+ "Work Order GL Account Setup") ----

    /** One setup row: legacy label, ERRS slot, currently-effective
     *  account code. Legacy slots with no ERRS engine consumer
     *  (Labor COG, Sublet COG, FET, Core, Haz, AP/AR Credit) are not
     *  exposed — the engine never reads them; see PARITY-ACCOUNTING.md. */
    public record SlotRow(String slot, String label, String code) {}

    /** Legacy label map for the ERRS slot set, in engine declaration
     *  order. Legacy form labels (corpus 16593-16760). */
    private static final String[][] SLOT_LABELS = {
        {AccountMap.WO_TOTAL, "Work Order Income"},
        {AccountMap.PARTS_REVENUE, "Parts Income"},
        {AccountMap.LABOR_REVENUE, "Labor Income"},
        {AccountMap.SUBLET_REVENUE, "Sublet Income"},
        {AccountMap.SHOP_SUPPLIES, "Shop Supplies Costs"},
        {AccountMap.SALES_TAX, "Sales Tax"},
        {AccountMap.DISCOUNTS, "Discounts"},
        {AccountMap.ACCOUNTS_RECEIVABLE, "Accounts Receivable"},
        {AccountMap.ACCOUNTS_PAYABLE, "Accounts Payable"},
        {AccountMap.PARTS_COG, "Parts Cost of Sales"},
        {AccountMap.CHECKING, "Checking"},
        {AccountMap.INVENTORY_ASSET, "Inventory Asset"},
        {"apExpense", "AP Expense"},
    };

    /** Effective slots + legacy labels for the setup form. */
    public List<SlotRow> setupRows() {
        Map<String, String> effective = engines.engine().config().slots();
        List<SlotRow> rows = new ArrayList<>();
        for (String[] def : SLOT_LABELS) {
            rows.add(new SlotRow(def[0], def[1],
                    effective.getOrDefault(def[0], "")));
        }
        return rows;
    }

    /**
     * Persist per-shop account-slot overrides (legacy tblMCIAcct was
     * one company-wide row; ERRS stores them in shop_preferences so
     * every shop can set its own codes). Every submitted code must
     * exist and be active in the served shop's chart — the engine
     * fails closed on unknown/inactive codes (compat-matrix 1.6), so
     * saving one would brick every mutation. Afterwards the cached
     * engine is invalidated so the next use rebuilds with the new map.
     *
     * @param codes slot name -> account code
     */
    public void saveSetup(Map<String, String> codes) {
        long shopId = engines.engine().config().shopId();
        Map<String, String> defaults = EngineHolder.slotDefaults();
        // Validate the full slot set first: a partial save must not
        // leave the shop with a half-updated account map.
        Map<String, String> validated = new LinkedHashMap<>();
        for (String slot : defaults.keySet()) {
            String raw = codes == null ? null : codes.get(slot);
            if (raw == null || raw.isBlank()) {
                throw new ErrsException.Validation(
                        "account code required for " + slot);
            }
            final String code = raw.trim();
            Map<String, Object> acct = engines.engine().readTx(conn ->
                    EngineDb.queryRow(conn,
                            "SELECT ledger_account_id, active"
                            + " FROM ledger_accounts"
                            + " WHERE shop_id = ? AND account_code = ?",
                            shopId, code));
            if (acct == null) {
                throw new ErrsException.Validation(
                        "no account " + code + " in the served shop"
                        + " (slot " + slot + ")");
            }
            Object active = acct.get("active");
            boolean isActive = active instanceof Boolean b ? b
                    : active instanceof Number n ? n.intValue() != 0
                    : false;
            if (!isActive) {
                throw new ErrsException.Validation(
                        "account " + code + " is not active"
                        + " (slot " + slot + ")");
            }
            validated.put(slot, code);
        }
        engines.engine().readTx(conn -> {
            for (var e : validated.entrySet()) {
                EngineDb.exec(conn,
                        "INSERT INTO shop_preferences (shop_id, pref_key,"
                        + " pref_value) VALUES (?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE"
                        + " pref_value = VALUES(pref_value)",
                        shopId, EngineHolder.slotPrefKey(e.getKey()),
                        e.getValue());
            }
            return null;
        });
        engines.invalidate();
    }

    // ---- GL Adjustments (legacy frmGLzGLAdjustments / zGLAdjustments,
    // corpus 17030+): a balanced manual journal entry — reason plus G/L
    // account lines, each a single debit OR credit, total debits equal
    // total credits. Posted through the engine JournalPoster (no raw GL
    // writes), so the entry is immutable, numbered, idempotency-keyed
    // and reversible like every other journal entry. ----

    /** One adjustment line: an account and an amount on one side only
     *  (the legacy Debit Amount / Credit Amount columns, exactly one
     *  filled per row — ck_journal_line_sides). */
    public record AdjustmentLine(long ledgerAccountId, BigDecimal amount,
                                 boolean debit, String description) {}

    /**
     * Post a balanced manual GL adjustment. Validation mirrors the
     * legacy form: a reason is required, at least two lines, each line
     * a positive amount on one side against an account that exists and
     * is active in the served shop; the engine enforces the balance
     * (total debits == total credits) and rejects zero/negative or
     * both-sides lines.
     *
     * <p>source_kind is {@code gl_adjustment}; each posting gets a
     * fresh unique source_reference so distinct adjustments are
     * distinct entries.
     *
     * @return journal_entry_id
     */
    public long postAdjustment(LocalDate date, String reason,
                               List<AdjustmentLine> lines) {
        if (date == null) {
            throw new ErrsException.Validation("entry date required");
        }
        String desc = reason == null ? "" : reason.trim();
        if (desc.isEmpty()) {
            throw new ErrsException.Validation(
                    "reason required (legacy Reason field)");
        }
        // QA F4 width cap (fx-probe-accounting-writes): the reason
        // lands in journal_entries.description — TEXT, 65535 BYTES
        // under utf8mb4; over-width used to surface as MySQL 1406 ->
        // Invariant 500. Cap at the edge, counted in BYTES.
        capBytes(desc, 65535, "reason");
        if (lines == null || lines.size() < 2) {
            throw new ErrsException.Validation(
                    "an adjustment requires at least two lines");
        }
        long shopId = engines.engine().config().shopId();
        var poster = engines.engine().journal();
        List<JournalPoster.Line> posterLines = new ArrayList<>();
        for (AdjustmentLine l : lines) {
            if (l == null) {
                throw new ErrsException.Validation(
                        "adjustment line required");
            }
            if (l.amount() == null || l.amount().signum() <= 0) {
                throw new ErrsException.Validation(
                        "line amount must be greater than zero");
            }
            // QA F4 width cap (fx-probe-accounting-writes):
            // journal_lines debit/credit are DECIMAL(19,2) — 17
            // integer digits max; overflow used to surface as MySQL
            // 1264 -> Invariant 500. Checked here (the convergence
            // point of the API and page adjustment edges).
            Money.fitWidth(l.amount(), 19, 2, "line amount");
            Map<String, Object> acct = engines.engine().readTx(conn ->
                    EngineDb.queryRow(conn,
                            "SELECT ledger_account_id, active"
                            + " FROM ledger_accounts"
                            + " WHERE shop_id = ? AND ledger_account_id = ?",
                            shopId, l.ledgerAccountId()));
            if (acct == null) {
                throw new ErrsException.Validation("account "
                        + l.ledgerAccountId()
                        + " is not in the served shop");
            }
            Object active = acct.get("active");
            boolean isActive = active instanceof Boolean b ? b
                    : active instanceof Number n ? n.intValue() != 0
                    : false;
            if (!isActive) {
                throw new ErrsException.Validation("account "
                        + l.ledgerAccountId() + " is not active");
            }
            String lineDesc = l.description() == null
                    || l.description().isBlank() ? desc : l.description();
            // journal_lines.description is VARCHAR(500) CHARACTERS
            // (both schemas); a line without its own description
            // mirrors the reason into it — cap the mirror too.
            capChars(lineDesc, 500, "line description");
            posterLines.add(l.debit()
                    ? JournalPoster.Line.dr(l.ledgerAccountId(),
                            l.amount(), lineDesc)
                    : JournalPoster.Line.cr(l.ledgerAccountId(),
                            l.amount(), lineDesc));
        }
        // Legacy footer invariant: Total Debits == Total Credits. The
        // engine re-checks (Invariant), but a client-side imbalance is
        // a 400 here, not a 500.
        BigDecimal dr = BigDecimal.ZERO;
        BigDecimal cr = BigDecimal.ZERO;
        for (AdjustmentLine l : lines) {
            if (l.debit()) {
                dr = dr.add(l.amount());
            } else {
                cr = cr.add(l.amount());
            }
        }
        if (dr.compareTo(cr) != 0) {
            throw new ErrsException.Validation(
                    "unbalanced entry: total debits " + dr
                    + " != total credits " + cr);
        }
        String reference = "ADJ-" + System.nanoTime();
        JournalPoster.Request request = new JournalPoster.Request(
                date, "gl_adjustment", reference, desc, posterLines);
        return engines.engine().readTx(conn ->
                poster.post(conn, request));
    }

    // ---- Period Close (legacy frmGLyGeneralLedgerCloseDialog,
    // kb/07-vm-lab): a From/To period plus a required equity (Retained
    // Earnings) account. Legacy "rolls all transactions into the
    // beginning balances" by zeroing Revenue (Account Type 3) and
    // Expense (Account Type 4) accounts into the equity account. ERRS
    // balances are derived from immutable journal lines, so the closing
    // entry IS the roll-forward: one balanced gl_close entry that
    // zeroes every revenue/expense account with posted activity in the
    // period into the equity account. The legacy destructive utilities
    // (Clear GL Transaction Records, Zero Beginning Balances, Erase
    // Chart) have no ERRS equivalent and are deliberately NOT
    // implemented (PARITY-ACCOUNTING.md). ----

    /** Active equity accounts for the close dialog's combo (legacy
     *  "RE Acct Sub ID": the query filters Account Type = equity). */
    public List<Map<String, Object>> equityOptions() {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT a.ledger_account_id, a.account_code, a.name"
                + " FROM ledger_accounts a WHERE a.shop_id = ?"
                + " AND a.account_type = 'equity' AND a.active"
                + " ORDER BY a.account_code",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("code", rs.getString(2));
                    m.put("name", rs.getString(3));
                    return m;
                }, engines.engine().config().shopId()));
    }

    /**
     * Close a period: post one balanced gl_close entry that zeroes all
     * posted revenue/expense activity in [from, to] into the equity
     * account. Validation mirrors the legacy dialog: the equity account
     * is required, must exist, be active and be an equity account
     * ("You did not select a Retained Earnings Account"); a period with
     * no revenue/expense activity is a validation error, not an empty
     * entry.
     *
     * <p>Idempotent per period: source_reference "CLOSE-&lt;from&gt;-
     * &lt;to&gt;" — closing the same period twice raises
     * {@link ErrsException.Duplicate} (409).
     *
     * @return journal_entry_id of the closing entry
     */
    public long closePeriod(LocalDate from, LocalDate to,
                            long equityAccountId) {
        if (from == null || to == null) {
            throw new ErrsException.Validation(
                    "from and to dates required");
        }
        Boundary.dateRange(from, to);
        long shopId = engines.engine().config().shopId();
        Map<String, Object> eq = engines.engine().readTx(conn ->
                EngineDb.queryRow(conn,
                        "SELECT account_type, active FROM ledger_accounts"
                        + " WHERE shop_id = ? AND ledger_account_id = ?",
                        shopId, equityAccountId));
        if (eq == null) {
            throw new ErrsException.Validation("equity account "
                    + equityAccountId + " is not in the served shop");
        }
        Object active = eq.get("active");
        boolean isActive = active instanceof Boolean b ? b
                : active instanceof Number n ? n.intValue() != 0
                : false;
        if (!isActive) {
            throw new ErrsException.Validation("equity account "
                    + equityAccountId + " is not active");
        }
        if (!"equity".equals(eq.get("account_type"))) {
            throw new ErrsException.Validation("equity account "
                    + equityAccountId + " is not an equity account"
                    + " (legacy requires a Retained Earnings account)");
        }
        // Legacy targets Account Type 3 (Revenue) and 4 (Expense);
        // per-account posted net (debits - credits) over the period.
        List<Map<String, Object>> nets = engines.engine().readTx(conn ->
                EngineDb.queryList(conn,
                        "SELECT l.ledger_account_id, a.account_type,"
                        + " COALESCE(SUM(l.debit), 0)"
                        + " - COALESCE(SUM(l.credit), 0) AS net"
                        + " FROM journal_lines l"
                        + " JOIN journal_entries j"
                        + " ON j.journal_entry_id = l.journal_entry_id"
                        + " JOIN ledger_accounts a"
                        + " ON a.ledger_account_id = l.ledger_account_id"
                        + " WHERE j.shop_id = ? AND j.status = 'posted'"
                        + " AND j.entry_date >= ? AND j.entry_date <= ?"
                        + " AND a.account_type IN ('revenue', 'expense')"
                        + " GROUP BY l.ledger_account_id, a.account_type",
                        rs -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", rs.getLong(1));
                            m.put("type", rs.getString(2));
                            m.put("net", rs.getBigDecimal(3));
                            return m;
                        }, shopId, from, to));
        List<JournalPoster.Line> lines = new ArrayList<>();
        BigDecimal equitySigned = BigDecimal.ZERO;
        for (var row : nets) {
            BigDecimal net = (BigDecimal) row.get("net");
            if (net.signum() == 0) {
                continue; // nothing to zero
            }
            equitySigned = equitySigned.add(net);
            long acctId = ((Number) row.get("id")).longValue();
            // Zero the account on the opposite side of its net
            // balance: debit a credit-balance account, credit a
            // debit-balance one.
            if (net.signum() > 0) {
                lines.add(JournalPoster.Line.cr(acctId, net,
                        "period close"));
            } else {
                lines.add(JournalPoster.Line.dr(acctId, net.negate(),
                        "period close"));
            }
        }
        if (lines.isEmpty()) {
            throw new ErrsException.Validation(
                    "no revenue or expense activity to close in the"
                    + " period " + from + " to " + to);
        }
        // One equity line offsets the account lines and carries the
        // period's net income (credit) or net loss (debit).
        if (equitySigned.signum() != 0) {
            if (equitySigned.signum() > 0) {
                lines.add(JournalPoster.Line.dr(equityAccountId,
                        equitySigned, "period close"));
            } else {
                lines.add(JournalPoster.Line.cr(equityAccountId,
                        equitySigned.negate(), "period close"));
            }
        }
        String reference = "CLOSE-" + from + "-" + to;
        JournalPoster.Request request = new JournalPoster.Request(
                to, "gl_close", reference,
                "Period close " + from + " to " + to, lines);
        return engines.engine().readTx(conn ->
                engines.engine().journal().post(conn, request));
    }
}