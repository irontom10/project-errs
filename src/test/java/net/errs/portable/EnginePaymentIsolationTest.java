package net.errs.portable;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.errs.engine.*;
import net.errs.engine.ap.ApService;
import net.errs.engine.ar.ArService;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import net.errs.engine.workorder.WoCalculator.TaxPolicy;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class EnginePaymentIsolationTest {
    private Connection fixture;
    private ErrsEngine engine;

    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL(PortableStore.experimentUrl());
        fixture = source.getConnection();
        PortableStore.initialize(fixture);
        try (var s = fixture.createStatement()) {
            s.execute("INSERT INTO shops(shop_id,name) VALUES (2,'Second')");
            s.execute("INSERT INTO customers(customer_id,company_name) VALUES (1,'Customer')");
            s.execute("INSERT INTO vendors(vendor_id,name) VALUES (1,'Vendor')");
            s.execute("INSERT INTO invoices(invoice_id,shop_id,customer_id,invoice_number,status,total_amount)"
                    + " VALUES (1,1,1,'A','issued',100),(2,2,1,'B','issued',200)");
            s.execute("INSERT INTO vendor_bills(vendor_bill_id,shop_id,vendor_id,status,total_amount)"
                    + " VALUES (1,1,1,'posted',100),(2,2,1,'posted',200)");
        }
        engine = new ErrsEngine(source, new ErrsEngine.Config(1,
                Map.of(AccountMap.CHECKING,"1000", AccountMap.ACCOUNTS_RECEIVABLE,"1040",
                        AccountMap.ACCOUNTS_PAYABLE,"1060"), 1, NegativePolicy.ALLOW, TaxPolicy.ON_GROSS));
        engine.accounts();
    }

    @AfterEach void close() throws Exception {
        fixture.close();
    }

    private void pay(long id, int amount, String ref, boolean vendor) {
        var value = BigDecimal.valueOf(amount);
        if (vendor) {
            engine.ap().payBills(1, value, "CHECK", LocalDateTime.now(), ref,
                    List.of(new ApService.Allocation(id, value)));
        } else {
            engine.ar().postPayment(1, value, "CHECK", LocalDateTime.now(), ref,
                    List.of(new ArService.Allocation(id, value)));
        }
    }

    @Test void foreignDocumentsRollBackEvenWithSameCustomerAndVendor() throws Exception {
        assertThrows(ErrsException.Validation.class, () -> pay(2, 20, "foreign-ar", false));
        assertThrows(ErrsException.Validation.class, () -> pay(2, 20, "foreign-ap", true));
        for (String table : List.of("customer_payments", "vendor_payments", "journal_entries")) {
            assertEquals(0, EngineDb.querySingle(fixture, "SELECT COUNT(*) FROM " + table,
                    rs -> rs.getInt(1)).intValue());
        }
    }

    @Test void partialPaymentsRespectRemainingBalanceAndShop() throws Exception {
        EngineDb.exec(fixture, "INSERT INTO customer_payments(shop_id,customer_id,payment_kind,"
                + "payment_method,amount,received_at) VALUES(2,1,'receipt','CHECK',30,CURRENT_TIMESTAMP)");
        for (boolean vendor : List.of(false, true)) {
            pay(1, 60, "first", vendor);
            // AP's over-allocation ceiling is Validation (9c91dcb);
            // AR's is still Invariant (FIXES-AP SUSPECTED).
            var expected = vendor ? ErrsException.Validation.class
                    : ErrsException.Invariant.class;
            var failure = assertThrows(expected, () -> pay(1, 50, "over", vendor));
            assertTrue(failure.getMessage().contains("exceeds remaining balance"));
            pay(1, 40, "last", vendor);
        }
        assertEquals(0, engine.ar().customerBalance(fixture, 1).signum());
        assertEquals(0, engine.ap().vendorBalance(fixture, 1).signum());
    }

    @Test void competingPaymentsCannotExceedBalance() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (boolean vendor : List.of(false, true)) {
                var ready = new CountDownLatch(2);
                var results = List.of("one", "two").stream().map(ref -> pool.submit(() -> {
                    ready.countDown();
                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                    try {
                        pay(1, 60, ref, vendor);
                        return 1;
                    } catch (ErrsException.Validation | ErrsException.Invariant rejected) {
                        assertTrue(rejected.getMessage().contains("exceeds remaining balance"),
                                rejected::getMessage);
                        return 0;
                    }
                })).toList();
                assertEquals(1, results.get(0).get(10, TimeUnit.SECONDS)
                        + results.get(1).get(10, TimeUnit.SECONDS));
            }
        }
        assertEquals(0, BigDecimal.valueOf(40).compareTo(engine.ar().customerBalance(fixture, 1)));
        assertEquals(0, BigDecimal.valueOf(40).compareTo(engine.ap().vendorBalance(fixture, 1)));
    }

    @Test void invalidAmountsFailBeforePosting() {
        for (BigDecimal bad : new BigDecimal[]{null, BigDecimal.ZERO, new BigDecimal("0.004"),
                BigDecimal.ONE.negate()}) {
            var rest = BigDecimal.TEN.subtract(Money.nz(bad));
            assertThrows(ErrsException.Validation.class, () -> engine.ar().postPayment(1,
                    BigDecimal.TEN, "CHECK", LocalDateTime.now(), "bad-ar",
                    List.of(new ArService.Allocation(1, bad), new ArService.Allocation(1, rest))));
            assertThrows(ErrsException.Validation.class, () -> engine.ap().payBills(1,
                    BigDecimal.TEN, "CHECK", LocalDateTime.now(), "bad-ap",
                    List.of(new ApService.Allocation(1, bad), new ApService.Allocation(1, rest))));
        }
    }
}
