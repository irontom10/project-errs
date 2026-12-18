package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import net.errs.engine.inventory.InventoryService;
import net.errs.engine.workorder.WoCalculator.Totals;
import net.errs.engine.workorder.WorkOrderService.Completion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Phase 1/4 integration tests: WO lifecycle, money math (kb/08 T1–T5),
 * inventory timing, close-out posting, replay safety, reopen/reclose,
 * delete-with-restore. Runs against the disposable MariaDB only.
 */
class EngineWorkOrderTest {

    private Env env;
    private final List<Env> extraEnvs = new ArrayList<>();
    private Handles h;
    private ErrsEngine engine;

    @BeforeEach
    void setUp() {
        Env e = TestEnv.newEnv();
        env = e;
        h = e.handles();
        engine = e.engine();
        engine.accounts(); // force account-map load
    }

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    // ---- T1/T2 labor math ------------------------------------------------

    @Test
    void laborTotalsUseBilledTimeHalfUp() {
        long wo = engine.workOrders().createWo("WO-T1", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "diagnostics", d("3.5"), d("50"),
                false, null, null, false);
        engine.workOrders().addLabor(wo, "rounding case", d("22.0127"),
                d("50"), false, null, null, false);
        Totals t = engine.readTx(c -> engine.workOrders().computeTotals(c, wo));
        // 3.5*50=175.00 ; 22.0127*50=1100.635 -> 1100.64 (half-up)
        assertEquals(0, d("1275.64").compareTo(t.laborTotal()));
        assertEquals(0, d("1275.64").compareTo(t.grandTotal()));
    }

    // ---- invoice copy fidelity (money correctness) --------------------------

    @Test
    void invoiceCopyKeepsFullPrecisionLaborProduct() {
        long wo = engine.workOrders().createWo("WO-PREC", h.customerId(),
                null, null, null, false, "diag", null);
        // 1.00004 h x 10000.00 = 10000.40 exactly. estimated_hours is
        // DECIMAL(12,8): the invoice copy must multiply the full-
        // precision hours and round the PRODUCT once (HALF_UP) — a CAST
        // to DECIMAL(19,4) would re-round the hours to 1.0000 first and
        // bill 10000.00 against a 10000.40 close-out. (Hours below
        // 0.00005 would also trip ck_invoice_line_qty on the DECIMAL
        // (18,4) quantity column — separate schema semantics, not this
        // copy path's concern.)
        engine.workOrders().addLabor(wo, "precision", d("1.00004"),
                d("10000"), false, null, null, false);
        Totals t = engine.readTx(c ->
                engine.workOrders().computeTotals(c, wo));
        assertEquals(0, d("10000.40").compareTo(t.laborTotal()));
        Completion comp = engine.workOrders().complete(wo, true, "CREDIT",
                "13");
        engine.runTx(c -> {
            BigDecimal line = EngineDb.querySingle(c,
                    "SELECT line_subtotal FROM invoice_lines"
                    + " WHERE invoice_id = ? AND line_kind = 'labor'",
                    rs -> rs.getBigDecimal(1), comp.invoiceId());
            assertEquals(0, d("10000.40").compareTo(line),
                    "invoice line must match the calculator product");
            BigDecimal total = EngineDb.querySingle(c,
                    "SELECT total_amount FROM invoices WHERE invoice_id = ?",
                    rs -> rs.getBigDecimal(1), comp.invoiceId());
            assertEquals(0, comp.totals().grandTotal().compareTo(total),
                    "invoice total must equal the posted WO total");
        });
    }

    // ---- addCharge input validation -----------------------------------------

    @Test
    void addChargeRejectsBadKindAndNullAmountAtEntry() {
        long wo = engine.workOrders().createWo("WO-CHGIN", h.customerId(),
                null, null, null, false, "diag", null);
        // null kind used to NPE on kind.equals(...) (500).
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().addCharge(wo, null, "x", d("1"), false));
        // null amount used to reach the NOT NULL column as a raw
        // SQLException (500); reject at entry instead.
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().addCharge(wo, "fee", "x", null, false));
        // unknown kind stays a Validation.
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().addCharge(wo, "tip", "x", d("1"), false));
    }

    // ---- updateWoEdit form validation ---------------------------------------

    @Test
    void updateWoEditRejectsMalformedFormAsValidation() {
        long wo = engine.workOrders().createWo("WO-EDITVAL", h.customerId(),
                null, null, null, false, "diag", null);
        // Each of these used to escape as NumberFormatException /
        // IllegalArgumentException (500) instead of Validation (400).
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().updateWoEdit(wo,
                        Map.of("salesTaxRate", "eight")));
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().updateWoEdit(wo,
                        Map.of("odometerIn", "12x")));
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().updateWoEdit(wo,
                        Map.of("receivedAt", "not-a-date")));
        // sales_tax_rate is DECIMAL(9,6): over-precision is rejected,
        // not silently rounded by the driver.
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().updateWoEdit(wo,
                        Map.of("salesTaxRate", "1.1234567")));
        // A valid edit still applies.
        engine.workOrders().updateWoEdit(wo,
                Map.of("salesTaxRate", "8.25", "odometerIn", "4242"));
        engine.runTx(c -> {
            Map<String, Object> row = EngineDb.queryRow(c,
                    "SELECT sales_tax_rate, odometer_in FROM work_orders"
                    + " WHERE work_order_id = ?", wo);
            assertEquals(0, d("8.25").compareTo(
                    (BigDecimal) row.get("sales_tax_rate")));
            assertEquals(4242L, ((Number) row.get("odometer_in")).longValue());
        });
    }

    // ---- T4 tax math -----------------------------------------------------

    @Test
    void taxRoundsOnceOnTaxableBase() {
        long wo = engine.workOrders().createWo("WO-T4", h.customerId(), null,
                null, d("0.08"), false, "diag", null);
        engine.workOrders().addPart(wo, null, null, "DEF002", d("3"),
                d("34.11"), null, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, true, false);
        Totals t = engine.readTx(c -> engine.workOrders().computeTotals(c, wo));
        // 3*34.11 = 102.33 base; 0.08*102.33 = 8.1864 -> 8.19
        assertEquals(0, d("102.33").compareTo(t.taxableBase()));
        assertEquals(0, d("8.19").compareTo(t.taxAmount()));
        assertEquals(0, d("110.52").compareTo(t.grandTotal()));
    }

    @Test
    void taxExemptWoPostsNoTaxLine() {
        long wo = engine.workOrders().createWo("WO-T4X", h.customerId(), null,
                null, d("0.08"), true, "diag", null);
        engine.workOrders().addPart(wo, null, null, "DEF002", d("3"),
                d("34.11"), null, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, true, false);
        Totals t = engine.readTx(c -> engine.workOrders().computeTotals(c, wo));
        assertEquals(0, BigDecimal.ZERO.compareTo(t.taxAmount()));
    }

    // ---- inventory timing (kb/08 §2.1, T8) --------------------------------

    @Test
    void stockPartsDecrementAtEntryNotClose() {
        long wo = engine.workOrders().createWo("WO-INV", h.customerId(), null,
                null, null, false, "diag", null);
        BigDecimal before = engine.readTx(c ->
                engine.inventory().onHand(c, h.partStockId()));
        engine.workOrders().addPart(wo, h.partStockId(), null, "stock part",
                d("4"), d("10"), d("6"), BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, true, false);
        BigDecimal afterEntry = engine.readTx(c ->
                engine.inventory().onHand(c, h.partStockId()));
        assertEquals(0, before.subtract(d("4")).compareTo(afterEntry));
        Completion comp = engine.workOrders().complete(wo, true, "CREDIT",
                "13");
        BigDecimal afterClose = engine.readTx(c ->
                engine.inventory().onHand(c, h.partStockId()));
        assertEquals(0, afterEntry.compareTo(afterClose),
                "close-out must not change on-hand");
    }

    @Test
    void nonStockPartsNeverMoveInventory() {
        long wo = engine.workOrders().createWo("WO-NS", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addPart(wo, h.partNonStockId(), null, "non-stock",
                d("2"), d("10"), null, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, true, false);
        BigDecimal onHand = engine.readTx(c ->
                engine.inventory().onHand(c, h.partNonStockId()));
        assertEquals(0, BigDecimal.ZERO.compareTo(onHand));
    }

    @Test
    void negativeStockRejectedUnderRejectPolicy() {
        Env strict = TestEnv.newEnv(
                InventoryService.NegativePolicy.REJECT,
                net.errs.engine.workorder.WoCalculator.TaxPolicy.ON_GROSS);
        extraEnvs.add(strict);
        long wo = strict.engine().workOrders().createWo("WO-NEG",
                strict.handles().customerId(), null, null, null, false,
                "diag", null);
        assertThrows(ErrsException.Validation.class, () ->
                strict.engine().workOrders().addPart(wo,
                        strict.handles().partStockId(), null, "too many",
                        d("1"), d("10"), null, BigDecimal.ZERO,
                        BigDecimal.ZERO, BigDecimal.ZERO, true, false));
        // rollback proof: no part line, no movement persisted
        long count = TestEnv.queryLong(strict.engine().db().dataSource(),
                "SELECT COUNT(*) FROM work_order_parts WHERE work_order_id = ?",
                wo);
        assertEquals(0, count);
    }

    // ---- close-out posting -------------------------------------------------

    @Test
    void closePostsBalancedEntryWithCorrectedShape() {
        long wo = engine.workOrders().createWo("WO-CLOSE", h.customerId(),
                null, null, d("0.08"), false, "diag", null);
        engine.workOrders().addLabor(wo, "labor", d("2"), d("50"), true,
                null, null, false);
        engine.workOrders().addPart(wo, h.partStockId(), null, "part",
                d("1"), d("20"), d("12"), d("1"), d("0.5"), d("0"),
                true, false);
        engine.workOrders().addCharge(wo, "fee", "shop supplies", d("5"),
                false);
        engine.workOrders().addCharge(wo, "discount", "goodwill", d("10"),
                false);
        Completion comp = engine.workOrders().complete(wo, true, "CREDIT",
                "13");
        // labor 100 (taxable) + part 21.50 (taxable) = base 121.50;
        // tax ON_GROSS 0.08*121.50 = 9.72; gross 126.50; -disc 10 => 126.22
        Totals t = comp.totals();
        assertEquals(0, d("126.22").compareTo(t.grandTotal()));
        assertEquals(0, d("9.72").compareTo(t.taxAmount()));
        // journal balance + shape
        engine.runTx(c -> {
            var bal = EngineDb.queryRow(c,
                    "SELECT COALESCE(SUM(debit),0) dr, COALESCE(SUM(credit),0) cr"
                    + " FROM journal_lines WHERE journal_entry_id = ?",
                    comp.journalEntryId());
            assertEquals(0, ((BigDecimal) bal.get("dr"))
                    .compareTo((BigDecimal) bal.get("cr")));
            var lines = EngineDb.queryList(c,
                    "SELECT a.account_code, l.debit, l.credit FROM journal_lines l"
                    + " JOIN ledger_accounts a ON a.ledger_account_id ="
                    + " l.ledger_account_id WHERE l.journal_entry_id = ?"
                    + " ORDER BY l.line_number",
                    (EngineDb.RowMapper<String>) rs -> rs.getString(1) + "|"
                            + rs.getBigDecimal(2) + "|" + rs.getBigDecimal(3),
                    comp.journalEntryId());
            // exact corrected entry shape:
            //   Dr 1040 AR 126.22 | Dr 5010 COGS 12.00 | Dr 3090 disc 10.00
            //   Cr 3020 labor 100.00 | Cr 3060 parts 21.50 | Cr 3080 fees 5.00
            //   Cr 2030 tax 9.72 | Cr 1200 inventory 12.00
            assertEquals(List.of(
                    "1040|126.22|0.00",
                    "5010|12.00|0.00",
                    "3090|10.00|0.00",
                    "3020|0.00|100.00",
                    "3060|0.00|21.50",
                    "3080|0.00|5.00",
                    "2030|0.00|9.72",
                    "1200|0.00|12.00"), lines);
        });
    }

    @Test
    void closeIsIdempotentPerWo() {
        long wo = engine.workOrders().createWo("WO-DUP", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("10"), false, null,
                null, false);
        engine.workOrders().complete(wo, false, "CASH", "C");
        assertThrows(ErrsException.Duplicate.class, () ->
                engine.workOrders().complete(wo, false, "CASH", "C"));
    }

    @Test
    void cashTermsPostDrCheckingNotAr() {
        long wo = engine.workOrders().createWo("WO-CASH", h.customerId(),
                null, null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("80"), false, null,
                null, false);
        Completion comp = engine.workOrders().complete(wo, false, "CASH", "C");
        engine.runTx(c -> {
            String code = EngineDb.querySingle(c,
                    "SELECT a.account_code FROM journal_lines l"
                    + " JOIN ledger_accounts a ON a.ledger_account_id ="
                    + " l.ledger_account_id WHERE l.journal_entry_id = ?"
                    + " AND (l.debit > 0) ORDER BY l.line_number LIMIT 1",
                    rs -> rs.getString(1), comp.journalEntryId());
            assertEquals("1000", code);
        });
    }

    @Test
    void subCentPartChargesRoundPerLineMatchingInvoiceLines() {
        // Charge columns are DECIMAL(19,4) and addPart accepts 3-4dp
        // charges. The invoice copies each part line as
        // ROUND(q*p,2)+core+haz+fet and rounds per line, but the
        // calculator summed raw extendeds and rounded once at the end —
        // two 0.005 core charges produced header 20.01 against line
        // sum 20.02.
        long wo = engine.workOrders().createWo("WO-SC", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addPart(wo, null, null, "p1", d("1"), d("10"),
                BigDecimal.ZERO, d("0.005"), BigDecimal.ZERO,
                BigDecimal.ZERO, false, false);
        engine.workOrders().addPart(wo, null, null, "p2", d("1"), d("10"),
                BigDecimal.ZERO, d("0.005"), BigDecimal.ZERO,
                BigDecimal.ZERO, false, false);
        Completion comp = engine.workOrders().complete(wo, false, "CASH", "C");
        assertEquals(0, d("20.02").compareTo(comp.totals().partsTotal()),
                "each 10.005 extended rounds to 10.01 per line");
        engine.runTx(c -> {
            BigDecimal lineSum = EngineDb.querySingle(c,
                    "SELECT COALESCE(SUM(line_subtotal), 0) FROM invoice_lines"
                    + " WHERE invoice_id = ? AND line_kind = 'part'",
                    rs -> rs.getBigDecimal(1), comp.invoiceId());
            assertEquals(0, d("20.02").compareTo(lineSum),
                    "invoice part lines must sum to the parts total");
            BigDecimal header = EngineDb.querySingle(c,
                    "SELECT subtotal FROM invoices WHERE invoice_id = ?",
                    rs -> rs.getBigDecimal(1), comp.invoiceId());
            assertEquals(0, d("20.02").compareTo(header),
                    "invoice header subtotal must equal the line sum");
        });
    }

    // ---- reopen / reclose (corrected vs legacy) -----------------------------

    @Test
    void reopenVoidsInvoiceAndReversesGl() {
        long wo = engine.workOrders().createWo("WO-RE", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("100"), false, null,
                null, false);
        Completion first = engine.workOrders().complete(wo, true, "CREDIT",
                "13");
        engine.workOrders().reopen(wo, "customer changed mind");
        engine.runTx(c -> {
            String st = EngineDb.querySingle(c,
                    "SELECT status FROM invoices WHERE invoice_id = ?",
                    rs -> rs.getString(1), first.invoiceId());
            assertEquals("void", st);
            String revCount = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries WHERE"
                    + " reverses_journal_entry_id = ?",
                    rs -> rs.getString(1), first.journalEntryId());
            assertEquals("1", revCount);
            String woStatus = EngineDb.querySingle(c,
                    "SELECT status FROM work_orders WHERE work_order_id = ?",
                    rs -> rs.getString(1), wo);
            assertEquals("open", woStatus);
        });
        // reclose with changed labor
        engine.workOrders().addLabor(wo, "extra", d("1"), d("50"), false,
                null, null, false);
        Completion second = engine.workOrders().reclose(wo, true, "CREDIT",
                "13", 2);
        assertEquals(0, d("150.00").compareTo(second.totals().grandTotal()));
        // original entry NOT modified (immutability)
        engine.runTx(c -> {
            String st = EngineDb.querySingle(c,
                    "SELECT status FROM journal_entries WHERE journal_entry_id = ?",
                    rs -> rs.getString(1), first.journalEntryId());
            assertEquals("posted", st);
        });
    }

    @Test
    void reopenWildcardWoNumberDoesNotTouchOtherWosEntries() {
        // WO numbers are free-form user input, so a number may contain
        // LIKE metacharacters. reopen() matched close entries with
        // source_reference LIKE '<woNumber>:close%' — an unescaped '_'
        // in 'WD_' matched WDX's ':close2' entry and reversed it, voiding
        // another WO's GL while its invoice stayed issued.
        long wdx = engine.workOrders().createWo("WDX", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addLabor(wdx, "l", d("1"), d("100"), false, null,
                null, false);
        engine.workOrders().complete(wdx, true, "CREDIT", "13");
        engine.workOrders().reopen(wdx, "first reopen");
        Completion wdxClose2 = engine.workOrders().reclose(wdx, true,
                "CREDIT", "13", 2);

        long wild = engine.workOrders().createWo("WD_", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addLabor(wild, "l", d("1"), d("10"), false, null,
                null, false);
        Completion wildClose = engine.workOrders().complete(wild, true,
                "CREDIT", "13");

        engine.workOrders().reopen(wild, "wildcard reopen");

        engine.runTx(c -> {
            Long foreign = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries"
                    + " WHERE reverses_journal_entry_id = ?",
                    rs -> rs.getLong(1), wdxClose2.journalEntryId());
            assertEquals(0L, foreign,
                    "reopening 'WD_' must not reverse WO 'WDX' close entries");
            String wdxStatus = EngineDb.querySingle(c,
                    "SELECT status FROM work_orders WHERE work_order_id = ?",
                    rs -> rs.getString(1), wdx);
            assertEquals("invoiced", wdxStatus);
            // the reopened WO's own close entry IS reversed
            Long own = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries"
                    + " WHERE reverses_journal_entry_id = ?",
                    rs -> rs.getLong(1), wildClose.journalEntryId());
            assertEquals(1L, own);
            String wildStatus = EngineDb.querySingle(c,
                    "SELECT status FROM work_orders WHERE work_order_id = ?",
                    rs -> rs.getString(1), wild);
            assertEquals("open", wildStatus);
        });
    }

    @Test
    void reopenAfterRecloseSucceedsAndReversesOnlyOutstandingEntries() {
        // close-1 entries stay status 'posted' after being reversed
        // (originals are immutable), so a second reopen re-selected them
        // and reverse() raised Duplicate — the whole reopen rolled back
        // and a WO could never be reopened after a reclose.
        long wo = engine.workOrders().createWo("WO-RE2", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("100"), false, null,
                null, false);
        Completion first = engine.workOrders().complete(wo, true, "CREDIT",
                "13");
        engine.workOrders().reopen(wo, "changed mind");
        Completion second = engine.workOrders().reclose(wo, true, "CREDIT",
                "13", 2);

        engine.workOrders().reopen(wo, "changed mind again");

        engine.runTx(c -> {
            Long rev1 = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries"
                    + " WHERE reverses_journal_entry_id = ?",
                    rs -> rs.getLong(1), first.journalEntryId());
            Long rev2 = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries"
                    + " WHERE reverses_journal_entry_id = ?",
                    rs -> rs.getLong(1), second.journalEntryId());
            assertEquals(1L, rev1, "close-1 stays reversed exactly once");
            assertEquals(1L, rev2, "close-2 is reversed by the second reopen");
            String status = EngineDb.querySingle(c,
                    "SELECT status FROM work_orders WHERE work_order_id = ?",
                    rs -> rs.getString(1), wo);
            assertEquals("open", status);
            Long issued = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM invoices WHERE work_order_id = ?"
                    + " AND status = 'issued'",
                    rs -> rs.getLong(1), wo);
            assertEquals(0L, issued, "both invoices are void");
        });
    }

    // ---- delete open WO (corrected vs legacy) -------------------------------

    @Test
    void deleteOpenWoRestoresStockAndAudits() {
        long wo = engine.workOrders().createWo("WO-DEL", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addPart(wo, h.partStockId(), null, "p", d("3"),
                d("10"), d("5"), BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, true, false);
        BigDecimal afterEntry = engine.readTx(c ->
                engine.inventory().onHand(c, h.partStockId()));
        engine.workOrders().deleteOpen(wo, "duplicate entry");
        BigDecimal afterDelete = engine.readTx(c ->
                engine.inventory().onHand(c, h.partStockId()));
        assertEquals(0, afterEntry.add(d("3")).compareTo(afterDelete));
        engine.runTx(c -> {
            String deleted = EngineDb.querySingle(c,
                    "SELECT deleted_at IS NOT NULL FROM work_orders"
                    + " WHERE work_order_id = ?", rs -> rs.getString(1), wo);
            assertEquals("1", deleted);
            Long audit = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM audit_events WHERE entity_type ="
                    + " 'work_order' AND entity_id = ? AND action = 'delete'",
                    rs -> rs.getLong(1), wo);
            assertTrue(audit >= 1);
        });
    }

    @Test
    void completedWoCannotBeDeleted() {
        long wo = engine.workOrders().createWo("WO-DEL2", h.customerId(),
                null, null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("10"), false, null,
                null, false);
        engine.workOrders().complete(wo, false, "CASH", "C");
        assertThrows(ErrsException.State.class, () ->
                engine.workOrders().deleteOpen(wo, "nope"));
    }

    // ---- state guards -------------------------------------------------------

    @Test
    void lineEditsRejectedAfterCompletion() {
        long wo = engine.workOrders().createWo("WO-LOCK", h.customerId(),
                null, null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("10"), false, null,
                null, false);
        engine.workOrders().complete(wo, false, "CASH", "C");
        assertThrows(ErrsException.State.class, () ->
                engine.workOrders().addLabor(wo, "late", d("1"), d("10"),
                        false, null, null, false));
    }

    @Test
    void duplicateWoNumberRejected() {
        engine.workOrders().createWo("WO-SAME", h.customerId(), null, null,
                null, false, "a", null);
        assertThrows(ErrsException.Duplicate.class, () ->
                engine.workOrders().createWo("WO-SAME", h.customerId(), null,
                        null, null, false, "b", null));
    }

    @Test
    void racedDuplicateWoNumberIsDuplicateNotInvariant() {
        // createWo's duplicate pre-check is a consistent read: under
        // REPEATABLE READ it can miss a same-number WO that a concurrent
        // submission commits after the snapshot, and the INSERT then
        // collides on uq_work_order_number. The 1062 must map to
        // Duplicate (the idempotent outcome, as for the payment inserts),
        // not Invariant 500. Reproduced deterministically: establish the
        // tx snapshot, commit the competing row behind it from another
        // connection, then create inside the same tx.
        ErrsException[] caught = new ErrsException[1];
        try {
            engine.runTx(c -> {
                assertEquals(0, EngineDb.querySingle(c,
                        "SELECT COUNT(*) FROM work_orders"
                        + " WHERE shop_id = ? AND work_order_number = ?",
                        rs -> rs.getInt(1), h.shopId(), "WO-RACE").intValue());
                try (Connection other =
                             engine.db().dataSource().getConnection()) {
                    EngineDb.exec(other,
                            "INSERT INTO work_orders (work_order_number,"
                            + " shop_id, customer_id, status)"
                            + " VALUES (?, ?, ?, 'open')",
                            "WO-RACE", h.shopId(), h.customerId());
                }
                caught[0] = assertThrows(ErrsException.class, () ->
                        engine.workOrders().createWo("WO-RACE",
                                h.customerId(), null, null, null, false,
                                "diag", null));
            });
        } catch (ErrsException.Invariant poisoned) {
            // expected: the nested failure marks the outer tx
            // rollback-only by design (EngineDb.inTx contract)
        }
        assertTrue(caught[0] instanceof ErrsException.Duplicate,
                "raced duplicate must be Duplicate, got " + caught[0]);
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
        TestEnv.closeAll(extraEnvs);
        extraEnvs.clear();
    }
}
