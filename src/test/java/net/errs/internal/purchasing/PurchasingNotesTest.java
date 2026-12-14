package net.errs.internal.purchasing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** The PO detail head form: a notes-only Save (blank date field)
 *  must not null the due date, an explicit date change still
 *  applies, and the date box renders a valid <input
 *  type="date"> value (YYYY-MM-DD from the java.sql.Date model). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PurchasingNotesTest {

    @Autowired
    PurchasingService purchasing;
    @Autowired
    DataSource ds;
    @Autowired
    MockMvc mvc;

    private long minVendor() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT MIN(vendor_id) FROM vendors");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long poWithDue(String due) throws Exception {
        Map<String, String> head = new HashMap<>();
        head.put("vendorId", String.valueOf(minVendor()));
        head.put("poNumber", "PNOTES-" + System.nanoTime());
        head.put("expectedAt", due);
        head.put("notes", "original notes");
        return purchasing.create(head,
                List.of(Map.<String, String>of("description", "scope line",
                        "quantity", "2", "unitCost", "1")));
    }

    private String dueDate(long poId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COALESCE(CAST(expected_at AS CHAR), '')"
                     + " FROM purchase_orders WHERE purchase_order_id = ?")) {
            ps.setLong(1, poId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    @Test
    void notesOnlySaveKeepsTheDueDate() throws Exception {
        long poId = poWithDue("2026-12-31");
        assertEquals("2026-12-31", dueDate(poId).substring(0, 10));

        // Notes-only save (blank date field).
        purchasing.updateNotes(poId, "edited notes", "");
        assertEquals("2026-12-31", dueDate(poId).substring(0, 10),
                "a blank date must keep the existing due date");
        assertEquals("edited notes", purchasing.get(poId).get("notes"));

        // Explicit date change still applies.
        purchasing.updateNotes(poId, "edited notes", "2027-01-15");
        assertEquals("2027-01-15", dueDate(poId).substring(0, 10));
    }

    @Test
    void detailDateBoxCarriesTheIsoValue() throws Exception {
        long poId = poWithDue("2026-12-31");
        String html = mvc.perform(get("/purchasing/" + poId))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("name=\"expectedAt\""),
                "the due-date box must render");
        assertTrue(html.contains("value=\"2026-12-31\""),
                "the date box must carry a valid YYYY-MM-DD value");
    }
}