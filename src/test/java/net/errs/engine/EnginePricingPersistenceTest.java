package net.errs.engine;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import net.errs.engine.pricing.PricingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Disposable database only. Apply pricing migration 013 before running. */
class EnginePricingPersistenceTest {

    private final List<TestEnv.Env> envs = new ArrayList<>();
    private final List<Long> categories = new ArrayList<>();

    @AfterEach
    void closeFixtures() throws Exception {
        TestEnv.closeAll(envs);
        envs.clear();
        // Categories outlive the env closure: parts.category_id points
        // at them, so the parts (env closure) go first, then the rows.
        try (java.sql.Connection c = TestEnv.dataSource()
                .getConnection()) {
            for (long cat : categories) {
                EngineDb.exec(c, "DELETE FROM part_categories"
                        + " WHERE category_id = ?", cat);
            }
            categories.clear();
        }
    }

    private static BigDecimal n(String s) { return new BigDecimal(s); }
    private static List<PricingService.Tier> tier(String percent) {
        return PricingService.parseMatrix("0," + percent);
    }
    private static void amount(String expected, BigDecimal actual) {
        assertEquals(0, n(expected).compareTo(actual));
    }
    @Test void precedenceAndShopIsolation() {
        var env = TestEnv.newEnv();
        envs.add(env);
        var e = env.engine();
        var h = env.handles();
        var p = e.pricing();
        long part = h.partNonStockId(), vendor = h.vendorId(), customer = h.customerId();
        long category = e.db().inTx(c -> {
            long id = EngineDb.insertReturnKey(c,
                    "INSERT INTO part_categories (category_code, name) VALUES (?, ?)",
                    "PR-" + java.util.UUID.randomUUID().toString().substring(0,8), "Pricing test");
            EngineDb.exec(c, "UPDATE parts SET category_id = ? WHERE part_id = ?", id, part);
            categories.add(id);
            return id;
        });
        p.saveProfile(customer, "D", "B", null);
        p.saveLevel("D", "fixed", n("165"));
        amount("165", p.labor(customer,null).price());
        p.saveProfile(customer,"D","B",n("150"));
        amount("150",p.labor(customer,null).price());
        p.saveMatrix("B","level",0,tier("20"));
        p.saveLevel("B","markup",null);
        amount("120",p.part(customer,part,vendor,n("100")).price());
        p.saveMatrix("B","category",category,tier("30"));
        amount("150",p.part(customer,part,vendor,n("100")).price());
        p.saveMatrix("B","vendor",vendor,tier("40"));
        amount("210",p.part(customer,part,vendor,n("100")).price());
        p.saveMatrix("B","customer",customer,tier("50"));
        var stacked = p.part(customer,part,vendor,n("100"));
        amount("280", stacked.price());
        amount("100", stacked.cost());
        assertEquals("vendor basis 140; markup: level + category " + category
                + " + customer " + customer, stacked.source());
        p.saveLevel("B","fixed",null);
        amount("252",p.part(customer,part,vendor,n("100")).price());
        p.saveMatrix("B","customer",customer,List.of());
        amount("182",p.part(customer,part,vendor,n("100")).price());
        p.saveMatrix("B","customer",customer,tier("50"));
        p.saveLevel("B","markup",null);
        String number = e.readTx(c -> EngineDb.querySingle(c,
                "SELECT part_number FROM parts WHERE part_id = ?",rs -> rs.getString(1),part));
        p.saveContract(customer,number,n("123.45"));
        var quote=p.part(customer,part,vendor,n("100"));
        amount("123.45",quote.price());
        assertEquals("contract price",quote.source());
        assertThrows(ErrsException.Validation.class,()->p.part(customer,part,vendor,null));

        long estimate=e.estimates().createEstimate("PR-EST-"+part,customer,null,"test",null);
        e.db().inTx(c -> {
            long line=e.estimates().addLine(estimate,new net.errs.engine.estimate.EstimateService.Line(
                    "part",part,null,"test",BigDecimal.ONE,quote.price(),false));
            p.snapshot("estimate",line,quote);
            return null;
        });
        p.saveContract(customer,number,n("200"));
        long wo=e.estimates().convertToWo(estimate,"PR-WO-"+part,null,BigDecimal.ZERO);
        e.readTx(c -> {
            var row=EngineDb.queryRow(c,"SELECT work_order_part_id, unit_price, unit_cost, vendor_id"
                    + " FROM work_order_parts WHERE work_order_id = ?",wo);
            amount("123.45",(BigDecimal)row.get("unit_price"));
            amount("100",(BigDecimal)row.get("unit_cost"));
            assertEquals(vendor,((Number)row.get("vendor_id")).longValue());
            assertEquals("contract price",p.decision("wo_part",((Number)row.get("work_order_part_id")).longValue()).source());
            return null;
        });
        var otherEnv = TestEnv.newEnv();
        envs.add(otherEnv);
        var other=otherEnv.engine().pricing();
        assertEquals("A",other.profile(customer).partsLevel());
        assertTrue(other.matrix("B","vendor",vendor).isEmpty());
        assertTrue(other.contracts(customer).isEmpty());
    }
}
