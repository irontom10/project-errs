package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Round-8 handoff: the legacy Check Mileage confirmation
 *  (vm/shots/mileprompt.png, errs-night-vm-*-direct.png) must consider
 *  the vehicle's previous reading from EVERY work order, not only the
 *  completed ones: legacy tblWorkorders carries ONE VehicleMilage
 *  column written at WO creation, while ERRS splits the reading into
 *  odometer_in (creation, createWo persists it) and odometer_out
 *  (completion). An open past WO therefore has a reading ONLY in
 *  odometer_in — MAX(odometer_out) missed it and silently skipped the
 *  prompt (dev data: 14 shop-363 WOs carry odometer_in without
 *  odometer_out). The fix unions both columns, keeps the shop+asset
 *  scoping (MileagePromptShopScopingTest), counts zero readings
 *  ("including 0") and excludes soft-deleted (void) WOs — legacy
 *  hard-deletes those. Yes re-posts the whole form (odometer +
 *  complaint preserved); No returns to the wizard and creates nothing.
 *  The VM example values (0 / 118021) are NOT hard-coded anywhere —
 *  the assertions plant their own readings, including the VM's
 *  zero-entered case (zeroEnteredAgainstPositivePreviousReadingPrompts
 *  plants 0 vs 700). Fixtures planted per-test
 *  and removed in cleanup. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CheckMileageFlowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long c : custIds) {
            exec("DELETE FROM work_orders WHERE customer_id = ?", c);
            exec("DELETE FROM customers WHERE customer_id = ?", c);
        }
        for (long a : assetIds) {
            exec("DELETE FROM assets WHERE asset_id = ?", a);
        }
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private long insert(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private long asset() throws Exception {
        long id = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", "R8M-" + System.nanoTime());
        assetIds.add(id);
        return id;
    }

    private long businessCustomer(String tag) {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "R8M-" + tag + "-" + System.nanoTime()));
        custIds.add(id);
        return id;
    }

    /** Plant a past WO with an optional in/out reading pair. */
    private void pastWo(long custId, long assetId, String status,
            Long odometerIn, Long odometerOut) throws Exception {
        insert("INSERT INTO work_orders (work_order_number, shop_id,"
                + " customer_id, asset_id, status, odometer_in,"
                + " odometer_out, created_at) VALUES (?, 363, ?, ?,"
                + " ?, ?, ?, '2026-01-01 08:00:00')",
                "R8M-" + System.nanoTime(), custId, assetId, status,
                odometerIn, odometerOut);
    }

    private long countWos(long custId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM work_orders"
                     + " WHERE customer_id = ? AND deleted_at IS NULL")) {
            ps.setLong(1, custId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    void openPastWoReadingPromptsAndYesKeepsOdometerAndComplaint()
            throws Exception {
        long cust = businessCustomer("OPEN");
        long asset = asset();
        // The gap: a past WO that never completed carries its reading
        // ONLY in odometer_in.
        pastWo(cust, asset, "open", 500L, null);

        // Entered 100 < previous 500 -> the confirmation interjects
        // (200, not the create redirect) with the planted values.
        String prompt = mvc.perform(post("/workorders")
                .param("customerId", String.valueOf(cust))
                .param("assetId", String.valueOf(asset))
                .param("odometerIn", "100")
                .param("complaint", "R8M complaint"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(prompt.contains("Check Mileage"),
                "the confirmation page must render");
        assertTrue(prompt.contains("The odometer reading you entered"
                + " was 100 and the previous reading was 500"
                + " would you like to continue."),
                "the message must carry the planted readings, never"
                + " hard-coded VM values");

        // No path: the page links back to the wizard and nothing is
        // created yet.
        assertTrue(prompt.contains("/workorders/new?customerId="),
                "No must return to the customer wizard");
        assertEquals(1, countWos(cust), "No must create nothing");

        // Yes path: the hidden re-post carries the whole form —
        // odometer AND complaint survive the confirmation.
        mvc.perform(post("/workorders")
                .param("customerId", String.valueOf(cust))
                .param("assetId", String.valueOf(asset))
                .param("odometerIn", "100")
                .param("complaint", "R8M complaint")
                .param("confirmMileage", "true"))
                .andExpect(status().is3xxRedirection());
        assertEquals(2, countWos(cust), "Yes must create the WO");
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT odometer_in, complaint FROM work_orders"
                     + " WHERE customer_id = ? AND deleted_at IS NULL"
                     + " ORDER BY work_order_id DESC LIMIT 1")) {
            ps.setLong(1, cust);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertEquals(100L, rs.getLong(1),
                        "Yes must preserve the entered odometer");
                assertEquals("R8M complaint", rs.getString(2),
                        "Yes must preserve the rest of the form");
            }
        }
    }

    @Test
    void zeroEnteredAgainstPositivePreviousReadingPrompts()
            throws Exception {
        long cust = businessCustomer("VMZERO");
        long asset = asset();
        // The VM evidence case (errs-night-vm-wo-created-direct.png):
        // the operator continued with the odometer at 0 against a
        // positive previous reading and the Check Mileage modal
        // interjected. Planted readings, never the VM's 0/118021.
        pastWo(cust, asset, "open", 700L, null);

        String prompt = mvc.perform(post("/workorders")
                .param("customerId", String.valueOf(cust))
                .param("assetId", String.valueOf(asset))
                .param("odometerIn", "0")
                .param("complaint", "R8M zero"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(prompt.contains("The odometer reading you entered"
                + " was 0 and the previous reading was 700"
                + " would you like to continue."),
                "the zero-entered confirmation must carry the planted"
                + " readings");

        // No path: back to the wizard, nothing created.
        assertTrue(prompt.contains("/workorders/new?customerId="),
                "No must return to the customer wizard");
        assertEquals(1, countWos(cust), "No must create nothing");

        // Yes path: the WO is created with the zero reading intact.
        mvc.perform(post("/workorders")
                .param("customerId", String.valueOf(cust))
                .param("assetId", String.valueOf(asset))
                .param("odometerIn", "0")
                .param("complaint", "R8M zero")
                .param("confirmMileage", "true"))
                .andExpect(status().is3xxRedirection());
        assertEquals(2, countWos(cust), "Yes must create the WO");
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT odometer_in FROM work_orders"
                     + " WHERE customer_id = ? AND deleted_at IS NULL"
                     + " ORDER BY work_order_id DESC LIMIT 1")) {
            ps.setLong(1, cust);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertEquals(0L, rs.getLong(1),
                        "Yes must preserve the entered zero odometer");
            }
        }
    }

    @Test
    void zeroReadingsCountAndMissingReadingsSkipThePrompt()
            throws Exception {
        long cust = businessCustomer("ZERO");
        long zeroAsset = asset();
        long bareAsset = asset();
        // "including 0": a zero reading IS a reading — the previous
        // reading is 0, so entered 0 does not go below it.
        pastWo(cust, zeroAsset, "open", 0L, null);
        mvc.perform(post("/workorders")
                .param("customerId", String.valueOf(cust))
                .param("assetId", String.valueOf(zeroAsset))
                .param("odometerIn", "0"))
                .andExpect(status().is3xxRedirection());
        // A void (soft-deleted) past WO is legacy-hard-deleted: its
        // reading must not prompt.
        long voidAsset = asset();
        pastWo(cust, voidAsset, "void", 900L, null);
        exec("UPDATE work_orders SET deleted_at = CURRENT_TIMESTAMP(6)"
                + " WHERE customer_id = ? AND asset_id = ?",
                cust, voidAsset);
        mvc.perform(post("/workorders")
                .param("customerId", String.valueOf(cust))
                .param("assetId", String.valueOf(voidAsset))
                .param("odometerIn", "10"))
                .andExpect(status().is3xxRedirection());
        // No readings at all: no prompt.
        mvc.perform(post("/workorders")
                .param("customerId", String.valueOf(cust))
                .param("assetId", String.valueOf(bareAsset))
                .param("odometerIn", "7"))
                .andExpect(status().is3xxRedirection());
        assertEquals(4, countWos(cust),
                "the live planted zero-WO plus the three"
                + " un-prompted creations (the void fixture WO is"
                + " soft-deleted and excluded)");
    }
}
