package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** The WO labor grid shows the BILLED hours (estimated_hours × rate, the
 *  WoCalculator invoice contract), not the recorded actual hours. Legacy
 *  lines with actual=0/est>0 are 83% of the corpus — they used to render
 *  "0 hrs / $0.00" in the grid while the invoice billed the estimate
 *  (Jesse Dec 17: "what the fuck is that?" on WO 18386). The grid's
 *  Hours×Ext must agree with the invoice. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderLaborBilledHoursTest {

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
    void laborGridShowsBilledHoursMatchingInvoice() throws Exception {
        long cid = -1;
        long wo = -1;
        try {
            cid = exec2("INSERT INTO customers (customer_kind,"
                    + " first_name, last_name) VALUES ('person',"
                    + " 'LBH', 'Test')");
            ids.add(cid);
            wo = exec2("INSERT INTO work_orders (shop_id,"
                    + " work_order_number, customer_id, status, received_at)"
                    + " VALUES ((SELECT shop_id FROM shops LIMIT 1), ?, ?,"
                    + " 'open', NOW(6))",
                    "LBH" + (System.nanoTime() % 1000000), cid);
            // The legacy WO 18386 shape: actual=0 recorded, est=1 billed.
            exec("INSERT INTO work_order_labor (work_order_id, line_number,"
                    + " description, actual_hours, estimated_hours,"
                    + " hourly_rate, taxable) VALUES (?, 1,"
                    + " 'INSP. UNIT FOR CUSTOMER COMPLAINT', 0, 1, 165, 1)", wo);
            String html = mvc.perform(get("/workorders/" + wo))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            List<String> cells = laborRowCells(html);
            assertTrue(cells.size() >= 5,
                    "labor row has #/Labor/Hours/Rate/Ext cells: " + cells);
            assertEquals("1", cells.get(2),
                    "Hours shows the billed estimate (1), not actual (0)");
            assertEquals("$165.00", cells.get(4),
                    "Ext = billed estimate × rate, agreeing with the invoice");
        } finally {
            if (wo > 0) {
                exec("DELETE FROM work_order_labor WHERE work_order_id = ?", wo);
                exec("DELETE FROM work_orders WHERE work_order_id = ?", wo);
            }
            for (long id : ids) {
                exec("DELETE FROM customers WHERE customer_id = ?", id);
            }
            ids.clear();
        }
    }

    /** Cells of the first labor-grid data row (the table with the Hours
     *  column), tags stripped. */
    private List<String> laborRowCells(String html) {
        int hoursTh = html.indexOf(">Hours</th>");
        assertTrue(hoursTh >= 0, "labor grid has a Hours column");
        int tableStart = html.lastIndexOf("<table", hoursTh);
        int tbody = html.indexOf("<tbody>", tableStart);
        int rowStart = html.indexOf("<tr>", tbody);
        int rowEnd = html.indexOf("</tr>", rowStart);
        assertTrue(rowStart >= 0 && rowEnd > rowStart, "labor data row found");
        String row = html.substring(rowStart, rowEnd);
        List<String> cells = new ArrayList<>();
        Matcher m = Pattern.compile("<td[^>]*>(.*?)</td>",
                Pattern.DOTALL).matcher(row);
        while (m.find()) {
            cells.add(m.group(1).replaceAll("<[^>]+>", "").trim());
        }
        return cells;
    }
}