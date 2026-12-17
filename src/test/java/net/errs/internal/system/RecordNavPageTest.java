package net.errs.internal.system;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Page-level coverage for frmPrevRec: the Previous/Next fragment
 *  renders on detail pages (MockMvc dev profile, tagged fixtures). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class RecordNavPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (Long id : woIds) {
            exec("DELETE FROM attachments WHERE shop_id = ? AND"
                    + " entity_type = 'workorder' AND entity_id = ?",
                    shop.shopId(), id);
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
        }
        for (Long id : custIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", id);
        }
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
        }
    }

    private long queryLong(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    void customerDetailShowsRecordNavigation() throws Exception {
        exec("INSERT INTO customers (customer_kind, company_name,"
                + " created_at, updated_at) VALUES ('business',"
                + " 'R8 Nav Fixtures', NOW(6), NOW(6))");
        long id = queryLong("SELECT MAX(customer_id) FROM customers");
        custIds.add(id);
        // newest record: Previous exists, Next does not
        mvc.perform(get("/customers/" + id))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Previous record")))
                .andExpect(result -> org.junit.jupiter.api.Assertions
                        .assertFalse(result.getResponse()
                                .getContentAsString()
                                .contains("Next record")));
        // an earlier record shows Next
        long earlier = queryLong(
                "SELECT customer_id FROM customers WHERE customer_id < ?"
                + " ORDER BY customer_id DESC LIMIT 1", id);
        mvc.perform(get("/customers/" + earlier))
                .andExpect(content().string(
                        containsString("Next record")));
    }

    @Test
    void workOrderDetailShowsRecordNavigation() throws Exception {
        exec("INSERT INTO customers (customer_kind, company_name,"
                + " created_at, updated_at) VALUES ('business',"
                + " 'R8 Nav Fixtures', NOW(6), NOW(6))");
        long custId = queryLong("SELECT MAX(customer_id) FROM customers");
        custIds.add(custId);
        exec("INSERT INTO work_orders (work_order_number, shop_id,"
                + " customer_id, status, created_at, updated_at)"
                + " VALUES ('T8NAV', ?, ?, 'open', NOW(6), NOW(6))",
                shop.shopId(), custId);
        long woId = queryLong("SELECT MAX(work_order_id) FROM work_orders"
                + " WHERE work_order_number = 'T8NAV' AND shop_id = ?",
                shop.shopId());
        woIds.add(woId);
        mvc.perform(get("/workorders/" + woId))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Previous record")));
    }
}
