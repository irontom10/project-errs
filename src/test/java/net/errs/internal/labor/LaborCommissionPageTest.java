package net.errs.internal.labor;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * frmCOMPartsLabor page surface (round-8 wave G): /labor/commissions
 * renders the engine-computed commission summary (money never computed
 * in the template) with the legacy cboEmpSum / txtEmpSumFrom /
 * txtEmpSumTo filter row. Fixtures plant into the configured dev shop
 * and delete in @AfterEach; nothing asserts against ambient rows.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class LaborCommissionPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;

    private final List<Long> employees = new ArrayList<>();
    private final List<Long> workOrders = new ArrayList<>();
    private final List<Long> customerRows = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection()) {
            for (long wo : workOrders) {
                EngineDb.exec(c, "DELETE FROM work_order_parts"
                        + " WHERE work_order_id = ?", wo);
                EngineDb.exec(c, "DELETE FROM work_order_labor"
                        + " WHERE work_order_id = ?", wo);
                EngineDb.exec(c, "DELETE FROM work_orders"
                        + " WHERE work_order_id = ?", wo);
            }
            for (long id : employees) {
                EngineDb.exec(c, "DELETE FROM employees"
                        + " WHERE employee_id = ?", id);
            }
            for (long id : customerRows) {
                EngineDb.exec(c, "DELETE FROM customers"
                        + " WHERE customer_id = ?", id);
            }
        }
    }

    @Test
    void pageRendersEngineTotalsAndFilterRow() throws Exception {
        long wo;
        long emp;
        String tag = java.util.UUID.randomUUID().toString()
                .substring(0, 8);
        try (Connection c = ds.getConnection()) {
            emp = EngineDb.insertReturnKey(c,
                    "INSERT INTO employees (employee_code, first_name,"
                    + " last_name) VALUES (?, 'Page',"
                    + " 'Commission')", "COMM-PAGE-" + tag);
            employees.add(emp);
            long cust = EngineDb.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', ?)", "COMM-PAGE " + tag);
            customerRows.add(cust);
            wo = EngineDb.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id) VALUES (?, ?, ?)",
                    "COMM-PAGE-WO-" + tag, shop.shopId(), cust);
            workOrders.add(wo);
            EngineDb.exec(c,
                    "INSERT INTO work_order_labor (work_order_id,"
                    + " line_number, description, estimated_hours,"
                    + " hourly_rate, employee_id, lcomp, lcomp_date)"
                    + " VALUES (?, 1, 'comm', 2.0, 80.00, ?, TRUE,"
                    + " NOW(6))", wo, emp);
            EngineDb.exec(c,
                    "INSERT INTO work_order_parts (work_order_id,"
                    + " line_number, description, quantity, unit_price,"
                    + " employee_id, pcomp, pcomp_date) VALUES (?, 1,"
                    + " 'comm part', 2, 9.50, ?, TRUE, NOW(6))", wo, emp);
        }

        var res = mvc.perform(get("/labor/commissions"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("Employee Commissions"),
                "the page carries the frmCOMPartsLabor title");
        assertTrue(html.contains("Page Commission"),
                "the commissioned employee surfaces");
        assertTrue(html.contains("160.00"),
                "labor commission 2.00 x 80.00 renders engine-computed");
        assertTrue(html.contains("19.00"),
                "parts commission 2 x 9.50 renders engine-computed");
        assertTrue(html.contains("name=\"from\"")
                && html.contains("name=\"to\"")
                && html.contains("name=\"employee\""),
                "the legacy cboEmpSum / Between filter row renders");

        // The Between window excludes the fixture labor line
        // (lcomp_date = today), but the parts commission SPANS all
        // periods (legacy qryEmpComParts has no date predicate).
        var past = mvc.perform(get("/labor/commissions")
                .param("from", "2001-01-01").param("to", "2001-12-31"))
                .andExpect(status().isOk()).andReturn();
        String pastHtml = past.getResponse().getContentAsString();
        assertTrue(!pastHtml.contains("160.00"),
                "the out-of-window labor commission drops out");
        assertTrue(pastHtml.contains("19.00"),
                "the parts commission spans all periods");
    }

    @Test
    void navMenuCarriesTheCommissionsItem() throws Exception {
        var res = mvc.perform(get("/labor/commissions"))
                .andExpect(status().isOk()).andReturn();
        assertTrue(res.getResponse().getContentAsString()
                .contains("/labor/commissions"),
                "the menubar contributor links the new surface");
    }
}