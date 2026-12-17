package net.errs.portable;

import com.healthmarketscience.jackcess.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** The legacy accounting carry-over (GL journal, AR, AP) pinned end to
 *  end through the real import: fixture MDB -> AutosExchange -> the
 *  shop schema, then every branch of the normalization and the skip
 *  classes asserted against the store. */
class AutosAccountingImportTest {
    @TempDir Path dir;
    Path source, shop;

    private Table table(Database db, String name, String... fields)
            throws IOException {
        var b = new TableBuilder(name);
        for (String f : fields) {
            String[] pair = f.split(":");
            b.addColumn(new ColumnBuilder(pair[0],
                    pair.length == 1 ? DataType.TEXT
                            : DataType.valueOf(pair[1])));
        }
        return b.toTable(db);
    }

    /** Jet dates: Jackcess hands back LocalDateTime. */
    private static java.util.Date dt(int y, int m, int d) {
        return new java.util.GregorianCalendar(y, m - 1, d).getTime();
    }

    private static BigDecimal m(String v) {
        return new BigDecimal(v);
    }

    @BeforeEach void fixture() throws Exception {
        source = dir.resolve("source.mdb");
        shop = dir.resolve("shop");
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            // The base tables AutosImport requires.
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName",
                    "CreditLim:MONEY").addRow(43, "Alpha", null);
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status").addRow("17950", 43, "Completed");
            table(db, "tblVendors", "VendorID", "CompanyName")
                    .addRow("V1", "Fleet Fittings");
            table(db, "tblWOLabor", "LaborID:LONG", "WorkOrderID");
            table(db, "tblWOParts", "WorkOrderPartID:LONG", "WorkOrderID");
            table(db, "tblEmployees", "EmployeeId");
            table(db, "tblParts", "PartID");

            // Chart: 1000/1040 exist in the seeded store (reused); the
            // sub-account codes do not (inserted, 'CODE-SUB' encoding).
            var chart = table(db, "tblGLChartofAccounts",
                    "ID:LONG", "Account Type:DOUBLE", "Account",
                    "Account Description", "Sub Account",
                    "Sub Account Description");
            chart.addRow(1, 1.0, "1000", "CHECKING", "", "");
            chart.addRow(2, 1.0, "1040", "ACCOUNTS RECEIVABLE", "", "");
            chart.addRow(3, 1.0, "4390", "UTILITIES", "300", "PHONE");
            chart.addRow(4, 4.0, "4390", "UTILITIES", "200", "ELECTRICITY");
            chart.addRow(5, 2.0, "2420", "FICA", "100", "FICA COMPANY");

            var txn = table(db, "tblGLTransactions",
                    "Transaction ID:LONG", "GL ID",
                    "Date Time Stamp:SHORT_DATE_TIME", "Account ID:LONG",
                    "GLDate:SHORT_DATE_TIME", "Debit:MONEY",
                    "Credit:MONEY", "Operation");
            // A: balanced pair -> posted.
            txn.addRow(1L, "0101010001", dt(2001, 1, 1), 1L, dt(2001, 1, 1),
                    m("100.0000"), m("0.0000"), "Opening transfer");
            txn.addRow(2L, "0101010001", dt(2001, 1, 1), 3L, dt(2001, 1, 1),
                    m("0.0000"), m("100.0000"), "Opening transfer");
            // B: unbalanced -> skipped.
            txn.addRow(3L, "0101010002", dt(2001, 1, 2), 1L, dt(2001, 1, 2),
                    m("50.0000"), m("0.0000"), "Bad entry");
            txn.addRow(4L, "0101010002", dt(2001, 1, 2), 2L, dt(2001, 1, 2),
                    m("0.0000"), m("30.0000"), "Bad entry");
            // C: zero marker row + real pair -> posted (marker dropped).
            txn.addRow(5L, "0101010003", dt(2001, 1, 3), 1L, dt(2001, 1, 3),
                    m("0.0000"), m("0.0000"), "Marker");
            txn.addRow(6L, "0101010003", dt(2001, 1, 3), 1L, dt(2001, 1, 3),
                    m("25.0000"), m("0.0000"), "Charge");
            txn.addRow(7L, "0101010003", dt(2001, 1, 3), 4L, dt(2001, 1, 3),
                    m("0.0000"), m("25.0000"), "Electric");
            // D: negative rows -> flipped to the positive opposite side.
            txn.addRow(8L, "0101010004", dt(2001, 1, 4), 2L, dt(2001, 1, 4),
                    m("-30.0000"), m("0.0000"), "Reversal");
            txn.addRow(9L, "0101010004", dt(2001, 1, 4), 1L, dt(2001, 1, 4),
                    m("0.0000"), m("-30.0000"), "Reversal");

            // AR: head 1 -> Alpha (43); head 9 -> customer 999 (never
            // imported, orphan head).
            var ahead = table(db, "tblARPaymentHeader",
                    "ARPayHeadID:LONG", "CustomerID:LONG",
                    "ARHDate:SHORT_DATE_TIME", "AmtDue:MONEY");
            ahead.addRow(1, 43, dt(2003, 1, 1), m("0.0000"));
            ahead.addRow(9, 999, dt(2003, 1, 1), m("0.0000"));
            var det = table(db, "tblARPaymentDetail",
                    "ARPayDetailID:LONG", "ARPayHeadID:LONG",
                    "WorkorderID", "ARDDate:SHORT_DATE_TIME",
                    "AmtDueC:MONEY", "Interest:MONEY", "Payment1:MONEY",
                    "P1Date:SHORT_DATE_TIME", "ARPaymentType1",
                    "PaymentAmt:MONEY", "Payment2:MONEY",
                    "P2Date:SHORT_DATE_TIME");
            // 100: open 200 charge, 50 paid by check.
            det.addRow(100, 1, "17950", dt(2003, 5, 1), m("200.0000"),
                    m("0.0000"), m("50.0000"), dt(2003, 6, 1), "2",
                    m("50.0000"), null, null);
            // 101: zero legacy charge -> skipped.
            det.addRow(101, 1, null, dt(2003, 5, 2), m("0.0000"),
                    m("0.0000"), null, null, null, null, null, null);
            // 102: head missing -> orphan detail, stays in source.
            det.addRow(102, 2, null, dt(2003, 5, 3), m("99.0000"),
                    m("0.0000"), null, null, null, null, null, null);
            // 103: fully paid charge -> paid invoice.
            det.addRow(103, 1, null, dt(2003, 5, 4), m("80.0000"),
                    m("0.0000"), m("80.0000"), dt(2003, 6, 2), "3",
                    m("80.0000"), null, null);
            // 104: orphan head (customer 999) -> skipped.
            det.addRow(104, 9, null, dt(2003, 5, 5), m("10.0000"),
                    m("0.0000"), null, null, null, null, null, null);
            // 105: refund adjustment (slot 2 negative): the net
            // PaymentAmt carries as one receipt, not the gross slot.
            det.addRow(105, 1, null, dt(2003, 5, 6), m("100.0000"),
                    m("0.0000"), m("120.0000"), dt(2003, 6, 3), "2",
                    m("100.0000"), m("-20.0000"), dt(2003, 6, 20));

            // AP: head 1 maps (V1); head 2 vendor unmapped; head 3 zero.
            var aph = table(db, "tblAPHeader",
                    "APHeadID:LONG", "VendorID", "InvoiceNumber",
                    "InvoiceDate:SHORT_DATE_TIME",
                    "DueDate:SHORT_DATE_TIME", "Amount:MONEY",
                    "Paid:MONEY");
            aph.addRow(1, "V1", "INV-1", dt(2004, 1, 15),
                    dt(2004, 2, 14), m("120.0000"), m("0.0000"));
            aph.addRow(2, "CASH", null, null, null, m("10.0000"),
                    m("0.0000"));
            aph.addRow(3, "V1", null, dt(2004, 3, 1), null,
                    m("0.0000"), m("0.0000"));
            aph.addRow(4, "V1", "INV-4", dt(2004, 4, 1), dt(2004, 5, 1),
                    m("5.0000"), m("0.0000"));
            var app = table(db, "tblAPPayments",
                    "LineNo:LONG", "APHeadID:LONG", "HowPaid",
                    "DatePaid:SHORT_DATE_TIME", "CHKNum", "AmtPaid:MONEY");
            app.addRow(1, 1, "2", dt(2004, 2, 1), "4019", m("120.0000"));
            // head 77 never imported -> orphan payment.
            app.addRow(2, 77, "2", dt(2004, 2, 2), "", m("5.0000"));
            // Check 4019 repeats -> the second payment's reference
            // falls back to the canonical AP-<head>-<line> form.
            app.addRow(3, 4, "2", dt(2004, 4, 15), "4019", m("5.0000"));
            var typ = table(db, "tblTypeofPayment",
                    "PaymentTermsID", "TypeofPayment");
            typ.addRow("2", "Check");
            typ.addRow("3", "Visa");
        }
    }

    Connection connect() throws Exception {
        return DriverManager.getConnection(PortableStore.url(shop), "sa", "");
    }

    void importIt() throws Exception {
        Files.createDirectories(shop);
        try (var c = connect()) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }
    }

    List<Map<String, Object>> rows(Connection c, String sql)
            throws SQLException {
        return net.errs.engine.EngineDb.queryList(c, sql, rs -> {
            var md = rs.getMetaData();
            var map = new LinkedHashMap<String, Object>();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                map.put(md.getColumnLabel(i), rs.getObject(i));
            }
            return map;
        });
    }

    static int compare(String expected, BigDecimal actual) {
        return new BigDecimal(expected).compareTo(actual);
    }

    /** GL: balanced entries post through the poster (entry number shape,
     *  code-resolved accounts), the unbalanced entry stays in source,
     *  zero marker rows drop, negatives flip. */
    @Test void glJournalCarriesWithNormalization() throws Exception {
        importIt();
        try (var c = connect()) {
            var entries = rows(c,
                    "SELECT j.entry_number, j.entry_date, j.description"
                    + " FROM journal_entries j"
                    + " WHERE j.source_kind = 'autos_gl'"
                    + " ORDER BY j.entry_number");
            assertEquals(3, entries.size(),
                    "unbalanced entry skipped, others posted");
            assertEquals("0101010001", entries.get(0).get("entry_number"),
                    "legacy yyMMdd+seq entry-number shape");

            var lines = rows(c,
                    "SELECT l.description AS line_desc, a.account_code,"
                    + " l.debit, l.credit"
                    + " FROM journal_lines l"
                    + " JOIN journal_entries j"
                    + "   ON j.journal_entry_id = l.journal_entry_id"
                    + " JOIN ledger_accounts a"
                    + "   ON a.ledger_account_id = l.ledger_account_id"
                    + " WHERE j.source_kind = 'autos_gl'"
                    + " ORDER BY line_desc, a.account_code");
            // Entry A: Dr CHECKING / Cr UTILITIES(4390-300).
            var a = lines.stream()
                    .filter(r -> "Opening transfer".equals(r.get("line_desc")))
                    .toList();
            assertEquals(2, a.size());
            assertEquals(0, compare("100.00", (BigDecimal) a.get(0).get("debit")),
                    "CHECKING carries the debit");
            assertEquals(0, compare("100.00", (BigDecimal) a.get(1).get("credit")),
                    "the inserted sub-account code carries the credit");
            // Entry C: the zero marker row is gone (2 lines, not 3).
            assertEquals(2, lines.stream()
                    .filter(r -> "Charge".equals(r.get("line_desc"))
                            || "Electric".equals(r.get("line_desc")))
                    .count(), "zero marker rows drop");
            // Entry D: -30 Dr on AR flips to a 30 credit; -30 Cr on
            // CHECKING flips to a 30 debit.
            var d = lines.stream()
                    .filter(r -> "Reversal".equals(r.get("line_desc")))
                    .toList();
            assertEquals(2, d.size());
            assertEquals(0, compare("30.00", (BigDecimal) d.stream()
                    .filter(r -> "1000".equals(r.get("account_code")))
                    .findFirst().orElseThrow().get("debit")));
            assertEquals(0, compare("30.00", (BigDecimal) d.stream()
                    .filter(r -> "1040".equals(r.get("account_code")))
                    .findFirst().orElseThrow().get("credit")));
            // Every posted entry links back to its legacy GL ID.
            assertEquals(3, (long) net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE external_table = 'tblGLTransactions'",
                    rs -> rs.getLong(1)),
                    "one link per posted entry");
        }
    }

    /** Chart: seeded codes are reused, missing legacy codes insert with
     *  the 'CODE-SUB' encoding and the legacy type mapping. */
    @Test void chartReusesSeededCodesAndInsertsMissing() throws Exception {
        importIt();
        try (var c = connect()) {
            assertEquals(1, (long) net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM ledger_accounts"
                    + " WHERE account_code = '1000'",
                    rs -> rs.getLong(1)), "seeded code not duplicated");
            var sub = rows(c,
                    "SELECT account_code, name, account_type"
                    + " FROM ledger_accounts"
                    + " WHERE account_code IN ('4390-300','4390-200',"
                    + " '2420-100') ORDER BY account_code");
            assertEquals(3, sub.size());
            // Code order: 2420-100, 4390-200, 4390-300.
            assertEquals("FICA (FICA COMPANY)", sub.get(0).get("name"));
            assertEquals("liability", sub.get(0).get("account_type"),
                    "legacy type 2 -> liability");
            assertEquals("UTILITIES (ELECTRICITY)", sub.get(1).get("name"));
            assertEquals("expense", sub.get(1).get("account_type"),
                    "legacy type 4 -> expense");
            assertEquals("UTILITIES (PHONE)", sub.get(2).get("name"));
        }
    }

    /** AR: charges become invoices (WO-linked), slots become allocated
     *  payments with the legacy method names; zero-charge and orphan
     *  rows stay in source; the derived balance nets correctly. */
    @Test void arChargesAndPaymentsCarry() throws Exception {
        importIt();
        try (var c = connect()) {
            var invoices = rows(c,
                    "SELECT i.invoice_number, i.status, i.total_amount,"
                    + " i.issued_on, i.work_order_id,"
                    + " w.work_order_number"
                    + " FROM invoices i LEFT JOIN work_orders w"
                    + "   ON w.work_order_id = i.work_order_id"
                    + " ORDER BY i.invoice_number");
            assertEquals(3, invoices.size(),
                    "zero-charge and orphan rows do not become invoices");
            assertEquals("ARD-100", invoices.get(0).get("invoice_number"));
            assertEquals("issued", invoices.get(0).get("status"));
            assertEquals(0, compare("200.00",
                    (BigDecimal) invoices.get(0).get("total_amount")));
            assertEquals("17950", invoices.get(0).get("work_order_number"),
                    "the charge links its legacy work order");
            assertEquals("paid", invoices.get(1).get("status"));
            assertEquals("paid", invoices.get(2).get("status"),
                    "the refund-adjusted row is net fully paid");

            var payments = rows(c,
                    "SELECT p.reference, p.payment_method, p.amount,"
                    + " a.invoice_id, i.invoice_number"
                    + " FROM customer_payments p"
                    + " JOIN customer_payment_allocations a"
                    + "   ON a.customer_payment_id = p.customer_payment_id"
                    + " JOIN invoices i ON i.invoice_id = a.invoice_id"
                    + " ORDER BY p.reference");
            assertEquals(3, payments.size());
            assertEquals("ARD-100-P1", payments.get(0).get("reference"));
            assertEquals("Check", payments.get(0).get("payment_method"),
                    "terms id 2 -> Check via tblTypeofPayment");
            assertEquals("Visa", payments.get(1).get("payment_method"));
            assertEquals("ARD-105-P1", payments.get(2).get("reference"));

            // The refund-adjusted invoice carries ONE net receipt
            // (PaymentAmt 100), not the gross 120 slot.
            var refundPay = rows(c,
                    "SELECT p.reference, p.amount, p.payment_method,"
                    + " p.notes FROM customer_payments p"
                    + " WHERE p.reference = 'ARD-105-P1'");
            assertEquals(1, refundPay.size());
            assertEquals(0, compare("100.00",
                    (BigDecimal) refundPay.get(0).get("amount")),
                    "the net receipt, not the gross slot");
            assertEquals("Check", refundPay.get(0).get("payment_method"));
            assertTrue(((String) refundPay.get(0).get("notes"))
                            .contains("net of refund adjustments"),
                    "the notes record the refund adjustment");

            // Alpha's derived balance: 200 + 80 + 100 - 50 - 80 - 100
            // = 150 (the refund-adjusted row nets to zero).
            BigDecimal balance = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT (SELECT COALESCE(SUM(total_amount),0) FROM invoices"
                    + " WHERE customer_id = (SELECT customer_id FROM customers"
                    + " WHERE company_name = 'Alpha') AND status IN"
                    + " ('issued','paid')) - (SELECT COALESCE(SUM(amount),0)"
                    + " FROM customer_payments WHERE customer_id ="
                    + " (SELECT customer_id FROM customers"
                    + " WHERE company_name = 'Alpha'))",
                    rs -> rs.getBigDecimal(1));
            assertEquals(0, compare("150.00", balance),
                    "charges minus payments nets the legacy open AR");
        }
    }

    /** AP: mapped vendors' headers become posted bills, payments
     *  allocate and settle the bill to paid; unmapped vendors, zero
     *  totals and orphan payments stay in source. */
    @Test void apBillsAndPaymentsCarry() throws Exception {
        importIt();
        try (var c = connect()) {
            var bills = rows(c,
                    "SELECT v.name, b.vendor_invoice_number, b.status,"
                    + " b.total_amount, b.bill_date, b.due_date"
                    + " FROM vendor_bills b JOIN vendors v"
                    + "   ON v.vendor_id = b.vendor_id ORDER BY b.vendor_bill_id");
            assertEquals(2, bills.size(),
                    "unmapped vendor and zero total stay in source");
            assertEquals("Fleet Fittings", bills.get(0).get("name"));
            assertEquals("INV-1", bills.get(0).get("vendor_invoice_number"));
            assertEquals("paid", bills.get(0).get("status"),
                    "the covering allocation settles the bill");
            assertEquals(0, compare("120.00",
                    (BigDecimal) bills.get(0).get("total_amount")));
            assertEquals("paid", bills.get(1).get("status"));

            var payments = rows(c,
                    "SELECT p.reference, p.payment_method, p.amount,"
                    + " b.vendor_invoice_number"
                    + " FROM vendor_payments p"
                    + " JOIN vendor_payment_allocations a"
                    + "   ON a.vendor_payment_id = p.vendor_payment_id"
                    + " JOIN vendor_bills b ON b.vendor_bill_id = a.vendor_bill_id");
            assertEquals(2, payments.size(), "orphan payment stays in source");
            assertEquals("4019", payments.get(0).get("reference"),
                    "the legacy check number carries as reference");
            assertEquals("Check", payments.get(0).get("payment_method"));
            assertEquals("AP-4-3", payments.get(1).get("reference"),
                    "the repeated check number falls back to the"
                    + " canonical carry-over reference");

            BigDecimal balance = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT (SELECT COALESCE(SUM(total_amount),0) FROM vendor_bills"
                    + " WHERE status IN ('posted','paid')) - (SELECT"
                    + " COALESCE(SUM(amount),0) FROM vendor_payments)",
                    rs -> rs.getBigDecimal(1));
            assertEquals(0, compare("0.00", balance),
                    "the vendor balance nets to zero");
        }
    }

    /** A replay posts nothing new: links skip, the poster's idempotency
     *  is the backstop, counts move to 'already carried'. */
    @Test void rerunIsIdempotent() throws Exception {
        importIt();
        try (var c = connect()) {
            long entriesBefore = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries"
                    + " WHERE source_kind = 'autos_gl'", rs -> rs.getLong(1));
            try (var db = DatabaseBuilder.open(source.toFile())) {
                var out = new AutosAccountingImport(c, db,
                        AutosAccountingImport.idsFromLinks(c), 1).run();
                assertEquals(0, out.glPosted());
                assertEquals(3, out.glExisting());
                assertEquals(0, out.arInvoices());
                assertEquals(0, out.arPayments());
                assertEquals(0, out.bills());
                assertEquals(0, out.apPayments());
            }
            long entriesAfter = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries"
                    + " WHERE source_kind = 'autos_gl'", rs -> rs.getLong(1));
            assertEquals(entriesBefore, entriesAfter,
                    "the replay changed nothing");
            assertEquals(3, (long) net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM invoices", rs -> rs.getLong(1)));
            assertEquals(2, (long) net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendor_bills", rs -> rs.getLong(1)));
        }
    }
}