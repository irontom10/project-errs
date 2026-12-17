package net.errs.portable;

import com.healthmarketscience.jackcess.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.engine.gl.JournalPoster;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static net.errs.engine.EngineDb.*;

/** Legacy accounting carry-over: GL journal, AR charges/payments and
 *  AP bills/payments from the imported Autos2000 MDB.
 *
 *  <p>Called at the end of {@link AutosImport#read} — every import
 *  carries the accounting — and re-runnable against an already imported
 *  shop from the embedded snapshot via {@link #idsFromLinks}. Idempotent:
 *  GL entries are keyed by legacy GL ID (JournalPoster idempotency plus
 *  the record link), AR/AP rows by external record links and unique
 *  references — a replay posts nothing new.
 *
 *  <p>Model notes:
 *  <ul>
 *   <li>GL: one journal entry per legacy GL ID, entry date = GLDate
 *       (the business date; the timestamp is the posting clock). Zero
 *       marker rows (the kb/08 §5.3 class ERRS does not reproduce) are
 *       dropped and negative rows flip to their positive opposite side —
 *       a signed debit of debit−credit carries both. Entries that do not
 *       balance after normalization, or hold fewer than two lines, are
 *       skipped and counted; they stay in source.</li>
 *   <li>AR: one invoice per tblARPaymentDetail row with a positive
 *       charge (total = AmtDueC; legacy Interest is zero throughout the
 *       corpus), one customer payment per filled slot (Payment1–6 with
 *       its ARPaymentType method and P-date), allocated to that invoice.
 *       Rows are projections like imported work orders — no journal is
 *       re-posted for them; the legacy GL journal already carries the
 *       charge/payment movements, so posting both would double the GL.</li>
 *   <li>AP: vendor bills from tblAPHeader (mapped vendors, positive
 *       totals) and vendor payments from tblAPPayments allocated to
 *       their bill; bills fully allocated become 'paid'. The legacy Paid
 *       column drifts (head 219), so allocations are the truth.</li>
 *   <li>Chart: legacy accounts resolve by code (sub-account encoded
 *       'CODE-SUB', the seeded encoding); missing codes are inserted
 *       with the legacy type mapping (1 asset, 2 liability, 3 revenue,
 *       4 expense, 5 equity). The seeded shop chart already carries the
 *       legacy chart, so this is normally a no-op.</li>
 *  </ul>
 */
final class AutosAccountingImport {

    /** source_kind stamped on carried GL entries. */
    static final String GL_SOURCE_KIND = "autos_gl";

    /** One carry-over run's outcome (counts; reasons go to the run log). */
    record Outcome(long glPosted, long glExisting, long glSkipped,
                   long arInvoices, long arPayments, long arSkipped,
                   long bills, long apPayments, long apSkipped) {
        String summary() {
            return "GL: " + glPosted + " posted, " + glExisting
                    + " already carried, " + glSkipped + " skipped"
                    + " | AR: " + arInvoices + " invoices, " + arPayments
                    + " payments, " + arSkipped + " rows skipped"
                    + " | AP: " + bills + " bills, " + apPayments
                    + " payments, " + apSkipped + " skipped";
        }
    }

    private final Connection c;
    private final Database db;
    private final Map<String, Map<String, Long>> ids;
    private final long shopId;
    private final JournalPoster poster;

    /** Legacy chart ID -> ledger_account_id. */
    private final Map<String, Long> chartIds = new HashMap<>();
    /** tblTypeofPayment PaymentTermsID -> TypeofPayment name. */
    private final Map<String, String> payTypes = new HashMap<>();
    /** Why rows were skipped — the carry-over log. */
    private final List<String> notes = new ArrayList<>();

    private long glPosted, glExisting, glSkipped;
    private long arInvoices, arPayments, arSkipped;
    private long bills, apPayments, apSkipped;

    AutosAccountingImport(Connection c, Database db,
                          Map<String, Map<String, Long>> ids, long shopId) {
        this.c = c;
        this.db = db;
        this.ids = ids;
        this.shopId = shopId;
        // JournalPoster operates on the caller's connection; the
        // SingleConnectionDataSource feeds its (posting-unused) EngineDb
        // handle the same connection, so a future db consumer stays
        // inside this transaction.
        this.poster = new JournalPoster(
                new EngineDb(new SingleConnectionDataSource(c, true)),
                shopId);
    }

    /** Run the carry-over on the caller's transaction. Each phase is
     *  optional: a source MDB without the accounting tables simply
     *  carries nothing from them (the required identity tables are
     *  AutosImport's fail-closed set). */
    Outcome run() throws SQLException, IOException {
        chart();
        payTypeNames();
        gl();
        ar();
        ap();
        System.out.printf("accounting carry-over: %s (%d notes)%n",
                new Outcome(glPosted, glExisting, glSkipped, arInvoices,
                        arPayments, arSkipped, bills, apPayments,
                        apSkipped).summary(), notes.size());
        for (String n : notes) System.out.println("  " + n);
        return new Outcome(glPosted, glExisting, glSkipped, arInvoices,
                arPayments, arSkipped, bills, apPayments, apSkipped);
    }

    /** The shop's linked legacy ids (customers/vendors/work orders),
     *  the shape AutosImport carries during an import. */
    static Map<String, Map<String, Long>> idsFromLinks(Connection c)
            throws SQLException {
        Map<String, Map<String, Long>> ids = new HashMap<>();
        for (String[] t : new String[][] {
                {"tblCustomers", "customers"},
                {"tblVendors", "vendors"},
                {"tblWorkorders", "work_orders"}}) {
            Map<String, Long> map = new HashMap<>();
            for (Object[] row : queryList(c,
                    "SELECT external_id, local_id FROM external_record_links"
                    + " WHERE external_system_id=1 AND external_table=?",
                    rs -> new Object[] {rs.getString(1), rs.getLong(2)},
                    t[0])) {
                map.put((String) row[0], (Long) row[1]);
            }
            ids.put(t[1], map);
        }
        return ids;
    }

    // ---- chart of accounts -----------------------------------------

    private void chart() throws SQLException, IOException {
        Table t = db.getTable("tblGLChartofAccounts");
        if (t == null) return;
        for (Row r : t) {
            String legacyId = trim(r.get("ID"));
            String acct = trim(r.get("Account"));
            if (legacyId.isEmpty() || acct.isEmpty()) continue;
            String sub = trim(r.get("Sub Account"));
            String code = sub.isEmpty() ? acct : acct + "-" + sub;
            Long existing = querySingle(c,
                    "SELECT ledger_account_id FROM ledger_accounts"
                    + " WHERE shop_id = ? AND account_code = ?",
                    rs -> rs.getLong(1), shopId, code);
            if (existing != null) {
                chartIds.put(legacyId, existing);
                continue;
            }
            String type = acctType(r.get("Account Type"));
            if (type == null) {
                notes.add("chart: unmapped account type for " + code);
                continue;
            }
            String desc = trim(r.get("Account Description"));
            String subDesc = trim(r.get("Sub Account Description"));
            if (!subDesc.isEmpty()) {
                desc = desc.isEmpty() ? subDesc : desc + " (" + subDesc + ")";
            }
            long id = insertReturnKey(c,
                    "INSERT INTO ledger_accounts (shop_id, account_code,"
                    + " name, account_type, active)"
                    + " VALUES (?, ?, ?, ?, TRUE)",
                    shopId, code, desc.isEmpty() ? code : desc, type);
            chartIds.put(legacyId, id);
        }
    }

    private static String acctType(Object v) {
        if (!(v instanceof Number n)) return null;
        return switch (n.intValue()) {
            case 1 -> "asset";
            case 2 -> "liability";
            case 3 -> "revenue";
            case 4 -> "expense";
            case 5 -> "equity";
            default -> null;
        };
    }

    private void payTypeNames() throws SQLException, IOException {
        Table t = db.getTable("tblTypeofPayment");
        if (t == null) return;
        for (Row r : t) {
            String id = trim(r.get("PaymentTermsID"));
            String name = trim(r.get("TypeofPayment"));
            if (!id.isEmpty() && !name.isEmpty()) payTypes.put(id, name);
        }
    }

    // ---- GL journal --------------------------------------------------

    private void gl() throws SQLException, IOException {
        Table t = db.getTable("tblGLTransactions");
        if (t == null) return;
        Map<String, List<Row>> entries = new TreeMap<>();
        for (Row r : t) {
            String glId = trim(r.get("GL ID"));
            if (glId.isEmpty()) {
                glSkipped++;
                continue;
            }
            entries.computeIfAbsent(glId, k -> new ArrayList<>()).add(r);
        }
        for (var e : entries.entrySet()) {
            String glId = e.getKey();
            if (linkLocalId("tblGLTransactions", glId) != null) {
                glExisting++;
                continue;
            }
            List<Row> rows = e.getValue();
            LocalDate date = null;
            for (Row r : rows) {
                date = dateOf(r.get("GLDate"), r.get("Date Time Stamp"));
                if (date != null) break;
            }
            if (date == null) {
                glSkipped++;
                notes.add("GL " + glId + ": no date");
                continue;
            }
            String desc = null;
            for (Row r : rows) {
                String op = trim(r.get("Operation"));
                if (!op.isEmpty()) {
                    desc = op;
                    break;
                }
            }
            List<JournalPoster.Line> lines = new ArrayList<>();
            BigDecimal dr = BigDecimal.ZERO;
            BigDecimal cr = BigDecimal.ZERO;
            boolean unmapped = false;
            for (Row r : rows) {
                Long acctId = chartIds.get(trim(r.get("Account ID")));
                if (acctId == null) {
                    unmapped = true;
                    break;
                }
                // Signed debit: debit - credit. Zero marker rows drop;
                // negatives flip to the positive opposite side; a both
                // sides row folds into its net.
                BigDecimal net = Money.round2(
                        money(r.get("Debit")).subtract(money(r.get("Credit"))));
                if (net.signum() == 0) continue;
                String op = truncate(trim(r.get("Operation")), 500);
                lines.add(net.signum() > 0
                        ? JournalPoster.Line.dr(acctId, net, op)
                        : JournalPoster.Line.cr(acctId, net.negate(), op));
                if (net.signum() > 0) dr = dr.add(net);
                else cr = cr.add(net.negate());
            }
            if (unmapped) {
                glSkipped++;
                notes.add("GL " + glId + ": unmapped account");
                continue;
            }
            if (lines.size() < 2 || dr.compareTo(cr) != 0) {
                glSkipped++;
                notes.add("GL " + glId + ": short/unbalanced after"
                        + " normalization (Dr " + dr + ", Cr " + cr + ")");
                continue;
            }
            try {
                long entryId = poster.post(c, new JournalPoster.Request(
                        date, GL_SOURCE_KIND, glId, desc, lines));
                link("journal_entry", entryId, "tblGLTransactions", glId);
                glPosted++;
            } catch (ErrsException.Duplicate dup) {
                glExisting++;
            }
        }
    }

    // ---- AR -----------------------------------------------------------

    private void ar() throws SQLException, IOException {
        Table heads = db.getTable("tblARPaymentHeader");
        Table det = db.getTable("tblARPaymentDetail");
        if (heads == null || det == null) return;
        Map<String, Long> headCustomer = new HashMap<>();
        Map<String, LocalDateTime> headDate = new HashMap<>();
        for (Row r : heads) {
            String hid = trim(r.get("ARPayHeadID"));
            LocalDateTime hdate = (LocalDateTime) r.get("ARHDate");
            if (!hid.isEmpty() && hdate != null) headDate.put(hid, hdate);
            Long cust = ref("customers", r.get("CustomerID"));
            if (cust == null) {
                notes.add("AR head " + hid + ": customer "
                        + trim(r.get("CustomerID")) + " not imported");
                continue;
            }
            headCustomer.put(hid, cust);
        }
        for (Row r : det) {
            String did = trim(r.get("ARPayDetailID"));
            String hid = trim(r.get("ARPayHeadID"));
            Long cust = headCustomer.get(hid);
            if (cust == null) {
                arSkipped++; // detail whose head is orphaned stays in source
                continue;
            }
            if (linkLocalId("tblARPaymentDetail", did) != null) continue;
            BigDecimal charge = Money.round2(money(r.get("AmtDueC")));
            if (charge.signum() <= 0) {
                arSkipped++; // zero/negative legacy charge rows
                continue;
            }
            LocalDateTime ard = (LocalDateTime) r.get("ARDDate");
            // Filled payment slots, in legacy order. A negative slot is
            // a legacy refund adjustment that PaymentAmt already nets
            // (strict mode carries no refund rows — kb/08 O7), so such
            // rows carry one net receipt instead of the gross slots.
            List<Object[]> slots = new ArrayList<>();
            boolean refunded = false;
            BigDecimal paid = BigDecimal.ZERO;
            for (int i = 1; i <= 6; i++) {
                BigDecimal amt = Money.round2(money(r.get("Payment" + i)));
                if (amt.signum() == 0) continue;
                if (amt.signum() < 0) {
                    refunded = true;
                    continue;
                }
                LocalDateTime when = (LocalDateTime) r.get("P" + i + "Date");
                if (when == null) when = ard;
                if (when == null) when = headDate.get(hid);
                if (when == null) {
                    arSkipped++;
                    notes.add("AR detail " + did + " slot " + i
                            + ": no date to place the payment");
                    continue;
                }
                slots.add(new Object[] {i, amt, when,
                        payMethod(r.get("ARPaymentType" + i)),
                        "Carried from Autos2000 AR slot " + i});
                paid = paid.add(amt);
            }
            if (refunded) {
                BigDecimal net = Money.round2(money(r.get("PaymentAmt")));
                Object[] first = slots.isEmpty() ? null : slots.get(0);
                slots.clear();
                if (net.signum() > 0 && first != null) {
                    slots.add(new Object[] {first[0], net, first[2],
                            first[3], "Carried from Autos2000 AR detail "
                            + did + " net of refund adjustments"});
                }
                paid = net.signum() > 0 ? net : BigDecimal.ZERO;
            }
            String status = paid.compareTo(charge) >= 0 ? "paid" : "issued";
            Long wo = ref("work_orders", r.get("WorkorderID"));
            long invId = insertReturnKey(c,
                    "INSERT INTO invoices (shop_id, customer_id,"
                    + " work_order_id, invoice_number, status, issued_on,"
                    + " subtotal, tax_amount, total_amount, posted_at, notes)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)",
                    shopId, cust, wo, "ARD-" + did, status,
                    ard == null ? null
                            : java.sql.Date.valueOf(ard.toLocalDate()),
                    charge, charge, ard,
                    "Carried from Autos2000 AR detail " + did);
            link("invoice", invId, "tblARPaymentDetail", did);
            arInvoices++;
            for (Object[] s : slots) {
                int slot = (Integer) s[0];
                BigDecimal amt = (BigDecimal) s[1];
                LocalDateTime when = (LocalDateTime) s[2];
                String reference = "ARD-" + did + "-P" + slot;
                Long dup = querySingle(c,
                        "SELECT customer_payment_id FROM customer_payments"
                        + " WHERE shop_id = ? AND reference = ?",
                        rs -> rs.getLong(1), shopId, reference);
                if (dup != null) {
                    arSkipped++;
                    continue;
                }
                long payId = insertReturnKey(c,
                        "INSERT INTO customer_payments (shop_id,"
                        + " customer_id, payment_kind, payment_method,"
                        + " amount, received_at, reference, notes)"
                        + " VALUES (?, ?, 'receipt', ?, ?, ?, ?, ?)",
                        shopId, cust, (String) s[3], amt, when, reference,
                        (String) s[4]);
                exec(c,
                        "INSERT INTO customer_payment_allocations"
                        + " (customer_payment_id, invoice_id, customer_id,"
                        + " amount) VALUES (?, ?, ?, ?)",
                        payId, invId, cust, amt);
                link("customer_payment", payId, "tblARPaymentDetail",
                        did + "-P" + slot);
                arPayments++;
            }
        }
    }

    // ---- AP -----------------------------------------------------------

    private void ap() throws SQLException, IOException {
        Table aph = db.getTable("tblAPHeader");
        if (aph == null) return;
        Table app = db.getTable("tblAPPayments");
        Map<String, Long> billByHead = new LinkedHashMap<>();
        Map<String, Long> vendorByHead = new LinkedHashMap<>();
        Map<String, LocalDate> dateByHead = new LinkedHashMap<>();
        for (Row r : aph) {
            String hid = trim(r.get("APHeadID"));
            if (hid.isEmpty()) continue;
            Long vendor = ref("vendors", r.get("VendorID"));
            if (vendor == null) {
                apSkipped++;
                notes.add("AP head " + hid + ": vendor '"
                        + trim(r.get("VendorID")) + "' not imported");
                continue;
            }
            BigDecimal amount = Money.round2(money(r.get("Amount")));
            if (amount.signum() <= 0) {
                apSkipped++; // zero-total legacy headers
                continue;
            }
            Long existing = linkLocalId("tblAPHeader", hid);
            if (existing != null) {
                billByHead.put(hid, existing);
                vendorByHead.put(hid, vendor);
                continue;
            }
            LocalDate billDate = dateOf(r.get("InvoiceDate"));
            LocalDate dueDate = dateOf(r.get("DueDate"));
            long billId = insertReturnKey(c,
                    "INSERT INTO vendor_bills (shop_id, vendor_id,"
                    + " vendor_invoice_number, bill_date, due_date, status,"
                    + " subtotal, tax_amount, total_amount)"
                    + " VALUES (?, ?, ?, ?, ?, 'posted', ?, 0, ?)",
                    shopId, vendor, nullIfEmpty(trim(r.get("InvoiceNumber"))),
                    billDate == null ? null : java.sql.Date.valueOf(billDate),
                    dueDate == null ? null : java.sql.Date.valueOf(dueDate),
                    amount, amount);
            link("vendor_bill", billId, "tblAPHeader", hid);
            billByHead.put(hid, billId);
            vendorByHead.put(hid, vendor);
            dateByHead.put(hid, billDate);
            bills++;
        }
        if (app != null) {
            Map<String, List<Row>> pays = new LinkedHashMap<>();
            for (Row r : app) {
                pays.computeIfAbsent(trim(r.get("APHeadID")),
                        k -> new ArrayList<>()).add(r);
            }
            for (var e : pays.entrySet()) {
                String hid = e.getKey();
                Long billId = billByHead.get(hid);
                if (billId == null) {
                    apSkipped++; // payment whose bill never landed
                    continue;
                }
                Long vendor = vendorByHead.get(hid);
                for (Row r : e.getValue()) {
                    String lineNo = trim(r.get("LineNo"));
                    BigDecimal amt = Money.round2(money(r.get("AmtPaid")));
                    if (amt.signum() <= 0) continue;
                    String key = lineNo.isEmpty() ? hid : lineNo;
                    if (linkLocalId("tblAPPayments", key) != null) continue;
                    String chk = trim(r.get("CHKNum"));
                    String method = payMethod(r.get("HowPaid"));
                    if ("Unspecified".equals(method) && !chk.isEmpty()) {
                        method = "Check"; // legacy: check number, no type
                    }
                    LocalDateTime paidAt = (LocalDateTime) r.get("DatePaid");
                    if (paidAt == null) {
                        LocalDate bd = dateByHead.get(hid);
                        paidAt = bd == null ? null : bd.atStartOfDay();
                    }
                    if (paidAt == null) {
                        apSkipped++;
                        notes.add("AP payment " + key + ": no date");
                        continue;
                    }
                    long payId = insertReturnKey(c,
                            "INSERT INTO vendor_payments (shop_id,"
                            + " vendor_id, amount, paid_at, payment_method,"
                            + " reference, notes) VALUES (?, ?, ?, ?, ?, ?,"
                            + " ?)",
                            shopId, vendor, amt, paidAt, method,
                            reference(chk, hid, key),
                            "Carried from Autos2000 AP payment " + key);
                    exec(c,
                            "INSERT INTO vendor_payment_allocations"
                            + " (vendor_payment_id, vendor_bill_id,"
                            + " vendor_id, amount) VALUES (?, ?, ?, ?)",
                            payId, billId, vendor, amt);
                    link("vendor_payment", payId, "tblAPPayments", key);
                    apPayments++;
                }
            }
        }
        settleBills(billByHead);
    }

    /** A bill whose allocations cover its total is paid (the derived
     *  balance is bills − payments either way; the status is the
     *  legacy Paid flag's equivalent). */
    private void settleBills(Map<String, Long> billByHead)
            throws SQLException {
        for (Long billId : new HashSet<>(billByHead.values())) {
            BigDecimal[] sum = querySingle(c,
                    "SELECT b.total_amount, COALESCE((SELECT"
                    + " SUM(a.amount) FROM vendor_payment_allocations a"
                    + " WHERE a.vendor_bill_id = b.vendor_bill_id), 0)"
                    + " FROM vendor_bills b WHERE b.vendor_bill_id = ?"
                    + " AND b.status = 'posted'",
                    rs -> new BigDecimal[] {rs.getBigDecimal(1),
                            rs.getBigDecimal(2)}, billId);
            if (sum != null && sum[1].compareTo(sum[0]) >= 0) {
                exec(c, "UPDATE vendor_bills SET status = 'paid'"
                        + " WHERE vendor_bill_id = ?", billId);
            }
        }
    }

    // ---- helpers ------------------------------------------------------

    private Long ref(String table, Object key) {
        Map<String, Long> map = ids.get(table);
        return map == null ? null : map.get(trim(key));
    }

    private Long linkLocalId(String externalTable, String externalId)
            throws SQLException {
        return querySingle(c,
                "SELECT local_id FROM external_record_links"
                + " WHERE external_system_id = 1 AND external_table = ?"
                + " AND external_id = ?",
                rs -> rs.getLong(1), externalTable, externalId);
    }

    private void link(String entityType, long localId, String externalTable,
                      String externalId) throws SQLException {
        exec(c,
                "INSERT INTO external_record_links (external_system_id,"
                + " entity_type, local_id, external_table, external_id)"
                + " VALUES (1, ?, ?, ?, ?)",
                entityType, localId, externalTable, externalId);
    }

    /** Payment method: legacy terms id via tblTypeofPayment, literal
     *  card/cash codes, else Unspecified. */
    private String payMethod(Object v) {
        String t = trim(v);
        if (t.isEmpty()) return "Unspecified";
        String name = payTypes.get(t);
        if (name != null) return truncate(name, 30);
        return switch (t) {
            case "C" -> "Cash";
            case "MC" -> "Mastercard";
            default -> truncate(t, 30);
        };
    }

    /** Vendor payment reference: the legacy check number when unique
     *  within the shop (uq_vendor_payment_ref), else the canonical
     *  carry-over reference — legacy check numbers repeat
     *  (check 4037 carries five payments in the corpus). The duplicate
     *  read sees this transaction's own inserts, so in-run repeats fall
     *  back too; the check number stays recoverable via the record
     *  link (tblAPPayments/LineNo) and the notes column. */
    private String reference(String chk, String hid, String key)
            throws SQLException {
        if (chk.isEmpty()) return "AP-" + hid + "-" + key;
        Long dup = querySingle(c,
                "SELECT vendor_payment_id FROM vendor_payments"
                + " WHERE shop_id = ? AND reference = ?",
                rs -> rs.getLong(1), shopId, chk);
        return dup == null ? chk : "AP-" + hid + "-" + key;
    }

    private static LocalDate dateOf(Object... values) {
        for (Object v : values) {
            if (v instanceof LocalDateTime dt) return dt.toLocalDate();
        }
        return null;
    }

    private static BigDecimal money(Object v) {
        return v instanceof Number n ? new BigDecimal(n.toString())
                : BigDecimal.ZERO;
    }

    private static String trim(Object v) {
        return v == null ? "" : v.toString().trim();
    }

    private static String nullIfEmpty(String s) {
        return s.isEmpty() ? null : s;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}