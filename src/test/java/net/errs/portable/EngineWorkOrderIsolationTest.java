package net.errs.portable;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.Map;
import net.errs.engine.ErrsEngine;
import net.errs.engine.ErrsException;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import net.errs.engine.workorder.WoCalculator.TaxPolicy;
import net.errs.engine.workorder.WorkOrderService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class EngineWorkOrderIsolationTest {
    private Connection fixture;
    private WorkOrderService orders;

    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL(PortableStore.experimentUrl());
        fixture = source.getConnection();
        PortableStore.initialize(fixture);
        try (var s = fixture.createStatement()) {
            s.execute("INSERT INTO shops(shop_id,name) VALUES (2,'Second')");
            s.execute("INSERT INTO customers(customer_id,company_name) VALUES (1,'Customer')");
            s.execute("INSERT INTO work_orders(work_order_id,shop_id,customer_id,work_order_number,sales_tax_rate)"
                    + " VALUES (1,1,1,'A',0.08),(2,2,1,'A',0.08)");
        }
        orders = new ErrsEngine(source, new ErrsEngine.Config(1, Map.of("checking","1000"),
                1, NegativePolicy.ALLOW, TaxPolicy.ON_GROSS)).workOrders();
    }

    @AfterEach void close() throws Exception {
        fixture.close();
    }

    private void labor(long id) {
        orders.addLabor(id, "Service", BigDecimal.ONE, BigDecimal.TEN, true, null, null, false);
    }

    @Test void editsAndCalculatedTotalsStayInShop() throws Exception {
        labor(1);
        assertEquals(new BigDecimal("10.80"), orders.displayTotals(fixture, 1).grandTotal());
        assertThrows(ErrsException.Validation.class, () -> labor(2));
        assertThrows(ErrsException.Validation.class, () -> orders.computeTotals(fixture, 2));
    }

    @Test void historicalTotalsStayInShop() throws Exception {
        try (var s = fixture.createStatement()) {
            s.execute("INSERT INTO mdb_work_totals(work_order_id,total) VALUES (1,42),(2,100)");
        }
        assertEquals(0, BigDecimal.valueOf(42).compareTo(orders.displayTotals(fixture, 1).grandTotal()));
        assertThrows(ErrsException.Validation.class, () -> orders.displayTotals(fixture, 2));
        assertThrows(ErrsException.Validation.class, () -> orders.updateComplaint(2, "other shop"));
    }
}
