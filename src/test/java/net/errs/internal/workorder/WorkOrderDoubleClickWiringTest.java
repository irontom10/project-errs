package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Jesse's vehicle double-click advance (round 7; live evidence
 *  errs-r8-live-evidence.md:5-14 — the City Of Albany -> 18044
 *  double-click flow works end to end). The wiring is two layers:
 *  the shared a2k.js dispatches errs:rowdblclick on every
 *  .a2k-grid row outside #errs-list after its native clicks (which
 *  already ran the row selection), and the new-WO wizard listens
 *  (customer row -> Continue click; vehicle row -> the WO form's
 *  requestSubmit()). This test pins BOTH layers against template/JS
 *  regressions at suite speed; the real double-click is replayed by
 *  the wave-F browser probe (screenshots + results JSON under
 *  ~/.hermes/cache/scratch/opencode/). Fixture planted per-test,
 *  removed in cleanup — never ambient data. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderDoubleClickWiringTest {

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
            exec("DELETE FROM asset_customer_links WHERE customer_id = ?", c);
            exec("DELETE FROM customers WHERE customer_id = ?", c);
        }
        for (long a : assetIds) {
            exec("DELETE FROM asset_customer_links WHERE asset_id = ?", a);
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

    /** Business customer carrying one linked vehicle. */
    private long customerWithAsset(String tag) throws Exception {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "business");
        f.put("companyName", "R8D-" + tag + "-" + System.nanoTime());
        long cust = customers.create(f);
        custIds.add(cust);
        long asset = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", "R8D-" + tag);
        assetIds.add(asset);
        exec("INSERT INTO asset_customer_links (asset_id, customer_id)"
                + " VALUES (?, ?)", asset, cust);
        return cust;
    }

    @Test
    void wizardCarriesTheDoubleClickListeners() throws Exception {
        String html = mvc.perform(get("/workorders/new"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // the wizard's errs:rowdblclick listener: vehicle rows submit
        // the WO form (create), customer rows drive Continue (advance).
        assertTrue(html.contains("errs:rowdblclick"),
                "the wizard must listen for the shared double-click event");
        assertTrue(html.contains("requestSubmit"),
                "vehicle-row double-click must submit the WO form");
        assertTrue(html.contains("go.click"),
                "customer-row double-click must drive the Continue button");
        assertTrue(html.contains("id=\"cs-continue\""),
                "Continue stays the single-click fallback");
    }

    @Test
    void selectedCustomerRendersDoubleClickableAssetRows()
            throws Exception {
        long cust = customerWithAsset("ROWS");
        String html = mvc.perform(get("/workorders/new")
                .param("customerId", String.valueOf(cust)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("data-asset="),
                "vehicle rows must carry the double-click asset target");
        assertTrue(html.contains("id=\"veh-hidden\""),
                "the hidden assetId input the double-click submits must"
                + " be present");
    }

    @Test
    void sharedScriptDispatchesTheRowDoubleClickEvent()
            throws Exception {
        String js;
        try (var in = getClass().getResourceAsStream(
                "/static/scripts/a2k.js")) {
            js = new String(in.readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
        assertTrue(js.contains("errs:rowdblclick"),
                "a2k.js must emit the row double-click event");
        assertTrue(js.contains(".a2k-grid tbody tr"),
                "the emitter must target shared grid rows");
        assertTrue(js.contains("#errs-list"),
                "the shared list keeps its prior behavior (no event)");
    }
}
