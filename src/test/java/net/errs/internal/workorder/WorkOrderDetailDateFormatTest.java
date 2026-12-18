package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** The WO detail Status panel dates render in the legacy US format
 *  (M/D/YYYY) for BOTH Received and Required — Jesse Dec 17 caught the
 *  panel mixing formats ("wtf???? we are using / and -"): Received came
 *  from the detail head's DATE_FORMAT('%c/%e/%Y') while Required leaked
 *  the ISO '%Y-%m-%d' string meant for the edit panel's date inputs. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderDetailDateFormatTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    javax.sql.DataSource ds;

    private final List<Long> ids = new ArrayList<>();

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private long exec2(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql,
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (java.sql.ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    void statusPanelDatesRenderUSFormat() throws Exception {
        long cid = -1;
        long wo = -1;
        try {
            cid = exec2("INSERT INTO customers (customer_kind,"
                    + " first_name, last_name) VALUES ('person',"
                    + " 'DFMT', 'Test')");
            ids.add(cid);
            wo = exec2("INSERT INTO work_orders (shop_id,"
                    + " work_order_number, customer_id, status,"
                    + " received_at, required_at) VALUES"
                    + " ((SELECT shop_id FROM shops LIMIT 1), ?, ?,"
                    + " 'open', NOW(6), NOW(6) + INTERVAL 1 DAY)",
                    "DFMT" + (System.nanoTime() % 1000000), cid);
            String html = mvc.perform(get("/workorders/" + wo))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertDateBox(html, "Received");
            assertDateBox(html, "Required");
        } finally {
            if (wo > 0) {
                exec("DELETE FROM work_orders WHERE work_order_id = ?", wo);
            }
            for (long id : ids) {
                exec("DELETE FROM customers WHERE customer_id = ?", id);
            }
            ids.clear();
        }
    }

    /** The datedbox immediately following the label must render
     *  M/D/YYYY (legacy US), never ISO. */
    private void assertDateBox(String html, String label) {
        int lbl = html.indexOf(">" + label + "</span>");
        assertTrue(lbl >= 0, label + " label renders");
        int box = html.indexOf("a2k-datedbox", lbl);
        assertTrue(box >= 0, label + " datedbox renders");
        int gt = html.indexOf('>', box);
        int end = html.indexOf("</div>", gt);
        String value = html.substring(gt + 1, end).trim();
        assertTrue(value.matches("\\d{1,2}/\\d{1,2}/\\d{4}"),
                label + " renders US M/D/YYYY, not ISO (Jesse Dec 17): ["
                + value + "]");
    }
}