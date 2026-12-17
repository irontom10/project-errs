package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.internal.ap.ApModuleService;
import net.errs.internal.vendor.VendorService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Accounts-payable module: bill entry through the engine (double entry),
 * payment allocation through ApService with engine ceilings, duplicate
 * payment reference idempotency (409), over-payment rejection, invalid
 * input (400) and read access to a historical (imported-style) bill.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineApTest {

    @Autowired
    ApModuleService ap;
    @Autowired
    VendorService vendors;
    @Autowired
    net.errs.engine.EngineHolder engines;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    DataSource ds;

    private long newVendor() {
        String suffix = String.valueOf(System.nanoTime());
        return vendors.create(Map.of(
                "vendorCode", "AVEND-" + suffix,
                "name", "AP TEST VENDOR " + suffix,
                "active", "true"));
    }

    private long newPart() throws Exception {
        try (var c = ds.getConnection()) {
            return TestEnv.insertReturnKey(c,
                    "INSERT INTO parts (part_number, description,"
                    + " stock_item, minimum_quantity, reorder_quantity)"
                    + " VALUES (?, 'AP test stock part', TRUE, 0, 0)",
                    "PAP-" + System.nanoTime());
        }
    }

    private String numberOf(long partId) {
        try (var c = ds.getConnection();
             var ps = c.prepareStatement(
                     "SELECT part_number FROM parts WHERE part_id = ?")) {
            ps.setLong(1, partId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long createBill(long vendorId, List<Map<String, String>> lines) {
        var result = ap.createBill(vendorId, "INV-" + System.nanoTime(),
                LocalDate.now(), LocalDate.now().plusDays(30), null,
                lines.stream().map(f -> ap.lineFromForm(f)).toList());
        return result.vendorBillId();
    }

    private static Map<String, String> line(String desc, String qty,
                                            String cost) {
        return Map.of("description", desc, "quantity", qty,
                "unitCost", cost);
    }

    private BigDecimal vendorBalance(long vendorId) {
        return engines.engine().readTx(
                c -> engines.engine().ap().vendorBalance(c, vendorId));
    }

    @Test
    void billAndPaymentHappyPath() throws Exception {
        long vendor = newVendor();
        long part = newPart();

        // bill with a part line and a free-description line through the API
        String invoice = "HAPPY-" + System.nanoTime();
        String billBody = mapper.writeValueAsString(Map.of(
                "vendorId", String.valueOf(vendor),
                "invoiceNumber", invoice,
                "billDate", LocalDate.now().toString(),
                "lines", List.of(
                        Map.of("partNumber", numberOf(part),
                                "quantity", "2", "unitCost", "12.50"),
                        Map.of("description", "freight",
                                "quantity", "1", "unitCost", "0.00"))));
        mvc.perform(post("/api/v1/ap/bills")
                .contentType("application/json").content(billBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.total").value(25.00));
        long billId = ap.bills(invoice, "open", 0, 10).get(0).id();

        // engine posted a balanced double entry
        engines.engine().readTx(c -> {
            var bal = EngineDb.queryRow(c,
                    "SELECT COALESCE(SUM(debit),0) dr,"
                    + " COALESCE(SUM(credit),0) cr FROM journal_lines"
                    + " WHERE journal_entry_id = (SELECT MAX(journal_entry_id)"
                    + " FROM journal_entries WHERE source_kind ="
                    + " 'vendor_bill' AND source_reference = ?)",
                    "BILL-" + billId);
            assertEquals(0, ((BigDecimal) bal.get("dr"))
                    .compareTo((BigDecimal) bal.get("cr")));
            return null;
        });

        // open bills show the full balance
        var open = ap.openBills(vendor);
        assertEquals(1, open.size());
        assertEquals(0, new BigDecimal("25.00")
                .compareTo((BigDecimal) open.get(0).get("balance")));

        // payment allocating the full bill through the API
        String payBody = mapper.writeValueAsString(Map.of(
                "vendorId", String.valueOf(vendor),
                "amount", "25.00",
                "method", "CHECK",
                "paidAt", LocalDate.now().toString(),
                "reference", "VPAY-HAPPY-" + System.nanoTime(),
                "allocations", List.of(Map.of(
                        "vendorBillId", billId, "amount", "25.00"))));
        mvc.perform(post("/api/v1/ap/payments")
                .contentType("application/json").content(payBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(25.00));

        // bill is paid, vendor balance nets to zero (engine-derived)
        var detail = ap.bill(billId);
        assertEquals("paid", detail.get("status"));
        assertEquals(0, BigDecimal.ZERO.compareTo(vendorBalance(vendor)),
                "balance must net to zero");
        // Query by this test's unique invoice number: the shared dev
        // shop now holds more than the 100-row list window, so an
        // empty-query assertion would rot as shop data grows.
        assertTrue(ap.bills(invoice, "paid", 0, 100).stream()
                .anyMatch(b -> b.id() == billId));
        assertTrue(ap.bills(invoice, "open", 0, 100).stream()
                .noneMatch(b -> b.id() == billId));
    }

    @Test
    void invalidApInputsRejected() throws Exception {
        long vendor = newVendor();

        // bill without lines
        assertThrows(ErrsException.Validation.class,
                () -> ap.createBill(vendor, "INV-X", LocalDate.now(),
                        null, null, List.of()));
        mvc.perform(post("/api/v1/ap/bills")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorId", String.valueOf(vendor),
                        "billDate", LocalDate.now().toString(),
                        "lines", List.of()))))
                .andExpect(status().isBadRequest());

        // bill without a date
        assertThrows(ErrsException.Validation.class,
                () -> ap.createBill(vendor, "INV-X", null, null, null,
                        List.of(ap.lineFromForm(
                                line("svc", "1", "10.00")))));

        // bill line with zero quantity
        assertThrows(ErrsException.Validation.class,
                () -> ap.createBill(vendor, "INV-X", LocalDate.now(),
                        null, null, List.of(ap.lineFromForm(
                                line("svc", "0", "10.00")))));

        // unknown vendor
        assertThrows(ErrsException.Validation.class,
                () -> ap.createBill(999999999L, "INV-X",
                        LocalDate.now(), null, null,
                        List.of(ap.lineFromForm(
                                line("svc", "1", "10.00")))));

        // payment without reference / method / allocations
        long billId = createBill(vendor,
                List.of(line("svc", "1", "10.00")));
        assertThrows(ErrsException.Validation.class,
                () -> ap.pay(new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("10.00"), "CHECK",
                        java.time.LocalDateTime.now(), "  ",
                        List.of(new ApModuleService.AllocationInput(
                                billId, new BigDecimal("10.00"))))));
        assertThrows(ErrsException.Validation.class,
                () -> ap.pay(new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("10.00"), "",
                        java.time.LocalDateTime.now(), "REF-"
                        + System.nanoTime(),
                        List.of(new ApModuleService.AllocationInput(
                                billId, new BigDecimal("10.00"))))));
        assertThrows(ErrsException.Validation.class,
                () -> ap.pay(new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("10.00"), "CHECK",
                        java.time.LocalDateTime.now(), "REF-"
                        + System.nanoTime(), List.of())));

        // allocation sum != payment amount (engine ceiling on the sum)
        long bill2 = createBill(vendor,
                List.of(line("svc", "1", "40.00")));
        assertThrows(ErrsException.Validation.class,
                () -> ap.pay(new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("10.00"), "CHECK",
                        java.time.LocalDateTime.now(), "REF-"
                        + System.nanoTime(),
                        List.of(new ApModuleService.AllocationInput(
                                bill2, new BigDecimal("5.00"))))));

        // API: missing reference -> 400
        mvc.perform(post("/api/v1/ap/payments")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorId", String.valueOf(vendor),
                        "amount", "10.00", "method", "CHECK",
                        "paidAt", LocalDate.now().toString(),
                        "allocations", List.of(Map.of(
                                "vendorBillId", billId,
                                "amount", "10.00"))))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void duplicatePaymentReferenceRejected() throws Exception {
        long vendor = newVendor();
        long billId = createBill(vendor,
                List.of(line("svc", "1", "10.00")));
        String ref = "VPAY-DUP-" + System.nanoTime();

        ap.pay(new ApModuleService.PaymentInput(vendor,
                new BigDecimal("10.00"), "CHECK",
                java.time.LocalDateTime.now(), ref,
                List.of(new ApModuleService.AllocationInput(billId,
                        new BigDecimal("10.00")))));

        // replay of the same reference: Duplicate (409), nothing written
        assertThrows(ErrsException.Duplicate.class,
                () -> ap.pay(new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("10.00"), "CHECK",
                        java.time.LocalDateTime.now(), ref,
                        List.of(new ApModuleService.AllocationInput(
                                billId, new BigDecimal("10.00"))))));
        mvc.perform(post("/api/v1/ap/payments")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorId", String.valueOf(vendor),
                        "amount", "10.00", "method", "CHECK",
                        "paidAt", LocalDate.now().toString(),
                        "reference", ref,
                        "allocations", List.of(Map.of(
                                "vendorBillId", billId,
                                "amount", "10.00"))))))
                .andExpect(status().isConflict());

        long count = engines.engine().readTx(c -> {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendor_payments"
                    + " WHERE reference = ?", rs -> rs.getLong(1), ref);
            return n == null ? 0 : n;
        });
        assertEquals(1, count, "exactly one payment row per reference");
    }

    @Test
    void nullPaymentReferenceRejectedAtEngine() throws Exception {
        long vendor = newVendor();
        long billId = createBill(vendor,
                List.of(line("svc", "1", "10.00")));
        // Engine-level idempotency-key contract: a NULL reference must
        // be rejected at entry — it bypasses the duplicate pre-check
        // (SQL NULL semantics) and the (shop_id, reference) unique key.
        assertThrows(ErrsException.Validation.class, () ->
                engines.engine().ap().payBills(vendor,
                        new BigDecimal("10.00"), "CHECK",
                        java.time.LocalDateTime.now(), null,
                        List.of(new net.errs.engine.ap.ApService.Allocation(
                                billId, new BigDecimal("10.00")))));
    }

    @Test
    void paymentAboveOpenBillsRejected() throws Exception {
        long vendor = newVendor();
        long billId = createBill(vendor,
                List.of(line("svc", "1", "40.00")));
        String ref = "VPAY-OVER-" + System.nanoTime();

        // engine ceiling: allocation above the bill balance is a
        // Validation (caller error, same class as the intra-payment
        // duplicate reclassification 7bd63f7) and the whole payment
        // transaction rolls back
        assertThrows(ErrsException.Validation.class,
                () -> ap.pay(new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("50.00"), "CHECK",
                        java.time.LocalDateTime.now(), ref,
                        List.of(new ApModuleService.AllocationInput(
                                billId, new BigDecimal("50.00"))))));

        long count = engines.engine().readTx(c -> {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendor_payments"
                    + " WHERE reference = ?", rs -> rs.getLong(1), ref);
            return n == null ? 0 : n;
        });
        assertEquals(0, count, "rejected payment must not persist");

        var detail = ap.bill(billId);
        assertEquals("posted", detail.get("status"));
        assertEquals(0, new BigDecimal("40.00")
                .compareTo((BigDecimal) detail.get("balance")));
        assertEquals(0, new BigDecimal("40.00")
                .compareTo(vendorBalance(vendor)));

        // API surfaces the engine rejection as JSON (Validation maps
        // to 400 under the shared error contract) and writes nothing
        mvc.perform(post("/api/v1/ap/payments")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorId", String.valueOf(vendor),
                        "amount", "50.00", "method", "CHECK",
                        "paidAt", LocalDate.now().toString(),
                        "reference", ref,
                        "allocations", List.of(Map.of(
                                "vendorBillId", billId,
                                "amount", "50.00"))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Validation"));
        count = engines.engine().readTx(c -> {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendor_payments"
                    + " WHERE reference = ?", rs -> rs.getLong(1), ref);
            return n == null ? 0 : n;
        });
        assertEquals(0, count);
    }

    @Test
    void overwidthBillAndPaymentFieldsRejected() throws Exception {
        long vendor = newVendor();
        List<ApModuleService.BillLineInput> one = List.of(
                ap.lineFromForm(line("svc", "1", "10.00")));

        // invoice number VARCHAR(100), line description VARCHAR(500)
        assertThrows(ErrsException.Validation.class, () -> ap.createBill(
                vendor, "I".repeat(101), LocalDate.now(), null, null, one));
        List<ApModuleService.BillLineInput> longDesc = List.of(
                ap.lineFromForm(line("D".repeat(501), "1", "10.00")));
        assertThrows(ErrsException.Validation.class, () -> ap.createBill(
                vendor, "INV-W1", LocalDate.now(), null, null, longDesc));
        // exactly at width is accepted (QA F4 contract)
        List<ApModuleService.BillLineInput> atWidth = List.of(
                ap.lineFromForm(line("D".repeat(500), "1", "10.00")));
        assertNotNull(ap.createBill(vendor, "I".repeat(100),
                LocalDate.now(), null, null, atWidth));

        // payment method VARCHAR(30), reference VARCHAR(150)
        long bill = createBill(vendor, List.of(line("svc", "1", "40.00")));
        assertThrows(ErrsException.Validation.class, () -> ap.pay(
                new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("40.00"), "M".repeat(31),
                        java.time.LocalDateTime.now(),
                        "VPAY-W-" + System.nanoTime(),
                        List.of(new ApModuleService.AllocationInput(
                                bill, new BigDecimal("40.00"))))));
        String base = "R" + System.nanoTime();
        assertThrows(ErrsException.Validation.class, () -> ap.pay(
                new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("40.00"), "CHECK",
                        java.time.LocalDateTime.now(),
                        base + "R".repeat(106 - base.length()),
                        List.of(new ApModuleService.AllocationInput(
                                bill, new BigDecimal("40.00"))))));
        // exactly at width accepted: method 30 + reference 105
        assertNotNull(ap.pay(new ApModuleService.PaymentInput(vendor,
                new BigDecimal("40.00"), "M".repeat(30),
                java.time.LocalDateTime.now(),
                base + "R".repeat(105 - base.length()),
                List.of(new ApModuleService.AllocationInput(
                        bill, new BigDecimal("40.00"))))));
    }

    @Test
    void oversizeDecimalsRejectedAtEntry() throws Exception {
        long vendor = newVendor();
        // quantity DECIMAL(18,4), unit cost DECIMAL(19,4)
        List<ApModuleService.BillLineInput> bigQty = List.of(
                ap.lineFromForm(line("svc", "1e30", "10.00")));
        assertThrows(ErrsException.Validation.class, () -> ap.createBill(
                vendor, "INV-DQ", LocalDate.now(), null, null, bigQty));
        List<ApModuleService.BillLineInput> bigCost = List.of(
                ap.lineFromForm(line("svc", "1", "1e30")));
        assertThrows(ErrsException.Validation.class, () -> ap.createBill(
                vendor, "INV-DC", LocalDate.now(), null, null, bigCost));
        // line total: a max-width qty x max-width cost overflows
        // DECIMAL(19,4) even though both inputs fit their own columns
        List<ApModuleService.BillLineInput> bigProduct = List.of(
                ap.lineFromForm(
                        line("svc", "99999999999999", "999999999999999")));
        assertThrows(ErrsException.Validation.class, () -> ap.createBill(
                vendor, "INV-DP", LocalDate.now(), null, null, bigProduct));
        // payment amount DECIMAL(19,2)
        long bill = createBill(vendor, List.of(line("svc", "1", "40.00")));
        assertThrows(ErrsException.Validation.class, () -> ap.pay(
                new ApModuleService.PaymentInput(vendor,
                        new BigDecimal("1e30"), "CHECK",
                        java.time.LocalDateTime.now(),
                        "VPAY-DD-" + System.nanoTime(),
                        List.of(new ApModuleService.AllocationInput(
                                bill, null)))));
    }

    @Test
    @SuppressWarnings("unchecked")
    void importedHistoricalBillReadable() throws Exception {
        // seed a legacy-style imported bill + partial payment directly
        // (read-only fixture in the shape tools/import_history.py leaves)
        String suffix = String.valueOf(System.nanoTime());
        long vendor;
        long billId;
        long paymentId;
        try (var c = ds.getConnection()) {
            vendor = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendors (vendor_code, name, active)"
                    + " VALUES (?, ?, TRUE)",
                    "HVEND-" + suffix, "HIST AP VENDOR " + suffix);
            billId = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_bills (shop_id, vendor_id,"
                    + " vendor_invoice_number, bill_date, due_date,"
                    + " status, subtotal, tax_amount, total_amount)"
                    + " VALUES (?, ?, ?, ?, ?, 'posted', 100.00, 0,"
                    + " 100.00)",
                    engines.engine().config().shopId(), vendor, "HIST-INV-" + suffix,
                    java.sql.Date.valueOf(LocalDate.now().minusDays(40)),
                    java.sql.Date.valueOf(LocalDate.now().minusDays(10)));
            TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_bill_lines (vendor_bill_id,"
                    + " line_number, description, quantity, unit_cost,"
                    + " line_total) VALUES (?, 1, 'legacy widget', 2,"
                    + " 50.00, 100.00)", billId);
            paymentId = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_payments (shop_id, vendor_id,"
                    + " amount, paid_at, payment_method, reference)"
                    + " VALUES (?, ?, 25.00, NOW(6), 'CHECK', ?)",
                    engines.engine().config().shopId(), vendor, "HIST-PAY-" + suffix);
            EngineDb.exec(c,
                    "INSERT INTO vendor_payment_allocations"
                    + " (vendor_payment_id, vendor_bill_id, vendor_id,"
                    + " amount) VALUES (?, ?, ?, 25.00)",
                    paymentId, billId, vendor);
        }

        // AP detail grid shows the historical bill with derived figures
        var rows = ap.bills("HIST-INV-" + suffix, "open", 0, 50);
        assertEquals(1, rows.size());
        var row = rows.get(0);
        assertEquals(billId, row.id());
        assertEquals(0, new BigDecimal("100.00").compareTo(row.total()));
        assertEquals(0, new BigDecimal("25.00").compareTo(row.paid()));
        assertEquals(0, new BigDecimal("75.00").compareTo(row.balance()));
        assertNotNull(row.ageDays());
        assertTrue(row.ageDays() >= 40, "age from bill_date, was "
                + row.ageDays());

        // detail view: lines + allocation provenance
        var detail = ap.bill(billId);
        assertEquals(1, ((List<Map<String, Object>>) detail
                .get("lines")).size());
        var allocs = (List<Map<String, Object>>) detail.get("allocations");
        assertEquals(1, allocs.size());
        assertEquals(0, new BigDecimal("25.00")
                .compareTo((BigDecimal) allocs.get(0).get("amount")));

        // engine-derived vendor balance nets the historical rows
        assertEquals(0, new BigDecimal("75.00").compareTo(
                vendorBalance(vendor)));

        // REST reads
        mvc.perform(get("/api/v1/ap/bills?q=HIST-INV-" + suffix))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/ap/bills/" + billId))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/ap/vendors/" + vendor + "/open-bills"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/ap/payments?q=HIST-PAY-" + suffix))
                .andExpect(status().isOk());
    }

    @Test
    void pagesRender() throws Exception {
        long vendor = newVendor();
        long billId = createBill(vendor,
                List.of(line("render check", "1", "5.00")));
        mvc.perform(get("/ap")).andExpect(status().isOk());
        mvc.perform(get("/ap/new")).andExpect(status().isOk());
        mvc.perform(get("/ap/new?vendorId=" + vendor))
                .andExpect(status().isOk());
        mvc.perform(get("/ap/bills/" + billId))
                .andExpect(status().isOk());
        mvc.perform(get("/ap/payments")).andExpect(status().isOk());
        mvc.perform(get("/ap/payments/new"))
                .andExpect(status().isOk());
        mvc.perform(get("/ap/payments/new?vendorId=" + vendor))
                .andExpect(status().isOk());
    }

    @Test
    void missingBillReferencesRejectedAtTheEdge() throws Exception {
        // QA-8 FK-existence sweep confirmation: the AP bill/payment
        // edges already validated their refs (requireVendor/requirePo/
        // requirePart in ApModuleService — the only callers of
        // ApService.postBill/payBills) — nonexistent refs must be
        // Validation 400, never the raw FK 500 shape.
        long vendor = newVendor();
        long billId = createBill(vendor,
                List.of(line("svc", "1", "10.00")));

        // bill line with a nonexistent part ref
        assertThrows(ErrsException.Validation.class,
                () -> ap.createBill(vendor, "INV-FKP", LocalDate.now(),
                        null, null,
                        List.of(new ApModuleService.BillLineInput(
                                999999999L, "fk part",
                                new BigDecimal("1"),
                                new BigDecimal("10.00")))));

        // bill against a nonexistent purchase order
        assertThrows(ErrsException.Validation.class,
                () -> ap.createBill(vendor, "INV-FKPO", LocalDate.now(),
                        null, 999999999L,
                        List.of(new ApModuleService.BillLineInput(
                                null, "svc", new BigDecimal("1"),
                                new BigDecimal("10.00")))));

        // payment against a nonexistent vendor (allocations valid —
        // requireVendor fires first)
        assertThrows(ErrsException.Validation.class,
                () -> ap.pay(new ApModuleService.PaymentInput(
                        999999999L, new BigDecimal("10.00"), "CHECK",
                        java.time.LocalDateTime.now(),
                        "VPAY-FK-" + System.nanoTime(),
                        List.of(new ApModuleService.AllocationInput(
                                billId, new BigDecimal("10.00"))))));
    }
}