package net.errs.portable;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import net.errs.engine.ErrsEngine;
import net.errs.engine.ErrsException;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import net.errs.engine.workorder.WoCalculator;
import net.errs.engine.workorder.WoCalculator.TaxPolicy;
import net.errs.engine.workorder.WorkOrderService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Display-path totals must tolerate legacy rows the strict calculator
 *  refuses (negative quantity/price = return/credit rows, the O7
 *  "unsupported legacy" set). QA-OFFICE known defect: list views run
 *  WoCalculator per displayed row, so ONE bad legacy row 400ed the
 *  whole WO list / closed-WO sort by Total. Write paths (invoice
 *  posting, close-out) keep the strict contract. */
class WoDisplayToleranceTest {

    // ---- pure calculator contract ------------------------------------

    @Test void tolerantSumsLegacyNegativeLinesAsStored() {
        var lines = List.<WoCalculator.Line>of(
                part("2", "10"), part("-1", "10"));
        assertThrows(ErrsException.Validation.class,
                () -> WoCalculator.compute(lines, d("0.08"), TaxPolicy.ON_GROSS));
        var t = WoCalculator.computeTolerant(lines, d("0.08"), TaxPolicy.ON_GROSS);
        // 20.00 - 10.00 = 10.00 gross, 8% tax 0.80, grand 10.80 — the
        // same shape SQL woTotal computes (SUM of per-line rounded).
        assertEquals(0, d("10.00").compareTo(t.partsTotal()));
        assertEquals(0, d("0.80").compareTo(t.taxAmount()));
        assertEquals(0, d("10.80").compareTo(t.grandTotal()));
    }

    @Test void tolerantFillsNullsAndSumsNegativeTaxAsStored() {
        var lines = List.<WoCalculator.Line>of(
                new WoCalculator.LaborLine(null, null, true));
        assertThrows(ErrsException.Validation.class,
                () -> WoCalculator.compute(lines, null, TaxPolicy.ON_GROSS));
        var t = WoCalculator.computeTolerant(lines, null, TaxPolicy.ON_GROSS);
        assertEquals(0, BigDecimal.ZERO.compareTo(t.grandTotal()));
        // negative legacy tax rate sums as stored, not a refused page
        var fees = List.<WoCalculator.Line>of(
                new WoCalculator.FeeLine(d("10"), true));
        assertThrows(ErrsException.Validation.class,
                () -> WoCalculator.compute(fees, d("-0.08"), TaxPolicy.ON_GROSS));
        var t2 = WoCalculator.computeTolerant(fees, d("-0.08"), TaxPolicy.ON_GROSS);
        assertEquals(0, d("-0.80").compareTo(t2.taxAmount()));
        assertEquals(0, d("9.20").compareTo(t2.grandTotal()));
    }

    private static WoCalculator.PartLine part(String qty, String price) {
        return new WoCalculator.PartLine(d(qty), d(price), null, null, null,
                null, true);
    }

    // ---- engine display path on a legacy-shaped row set ---------------

    private Connection fixture;
    private WorkOrderService orders;

    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL(PortableStore.experimentUrl());
        fixture = source.getConnection();
        PortableStore.initialize(fixture);
        try (var s = fixture.createStatement()) {
            s.execute("INSERT INTO customers(customer_id,company_name) VALUES (1,'Customer')");
            s.execute("INSERT INTO work_orders(work_order_id,shop_id,customer_id,"
                    + "work_order_number,sales_tax_rate)"
                    + " VALUES (1,1,1,'LEG-1',0.08)");
            // Legacy-shaped rows: quantity/unit_price are NOT NULL in the
            // schema, but negatives are real legacy data (returns/credits).
            s.execute("INSERT INTO work_order_parts(work_order_id,line_number,"
                    + "description,quantity,unit_price,taxable)"
                    + " VALUES (1,1,'Filter',2,10,1),(1,2,'Return - filter',-1,10,1)");
        }
        orders = new ErrsEngine(source, new ErrsEngine.Config(1,
                Map.of("checking", "1000"), 1, NegativePolicy.ALLOW,
                TaxPolicy.ON_GROSS)).workOrders();
    }

    @AfterEach void close() throws Exception {
        fixture.close();
    }

    @Test void displayTotalsTolerateLegacyRowsStrictStillRefuses()
            throws Exception {
        // Display path: 20.00 - 10.00 = 10.00 gross, 8% tax 0.80,
        // grand 10.80 — the same shape SQL woTotal computes, so the
        // list, the sort expression and the detail page agree.
        assertEquals(0, d("10.80").compareTo(orders.displayTotals(fixture, 1).grandTotal()));
        // Strict contract stays on the write paths.
        assertThrows(ErrsException.Validation.class,
                () -> orders.computeTotals(fixture, 1));
    }

    private static BigDecimal d(String s) { return new BigDecimal(s); }
}