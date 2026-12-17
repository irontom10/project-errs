package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineHolder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Work Order GL Account Setup (legacy frmMCIAcct / tblMCIAcct). The
 *  setup form renders the ERRS slot set with legacy labels and persists
 *  per-shop overrides in shop_preferences; the engine rebuilds with the
 *  new map. Fixtures are deleted by id and the slot prefs removed in
 *  finally blocks — the shared disposable DB persists across runs. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class GlSetupTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;
    @Autowired
    EngineHolder engines;
    @Autowired
    ShopContext shopContext;
    @Autowired
    DataSource ds;

    private final List<Long> createdAccounts = new ArrayList<>();
    private final List<String> prefKeys = new ArrayList<>();

    private long shopId() {
        return shopContext.shopId();
    }

    /** Slot -> currently-effective code, captured before mutation. */
    private Map<String, String> currentSlots() {
        Map<String, String> m = new LinkedHashMap<>();
        for (var r : accounting.setupRows()) {
            m.put(r.slot(), r.code());
        }
        return m;
    }

    private long fixtureAccount(String run, boolean active) throws Exception {
        long id = accounting.saveAccount(null, "SU" + run,
                "setup fixture " + run, "expense", null, active);
        createdAccounts.add(id);
        return id;
    }

    /** Form params carrying the current codes for every slot except
     *  {@code overrideSlot}, which uses {@code overrideCode}. */
    private org.springframework.util.MultiValueMap<String, String> form(
            Map<String, String> current, String overrideSlot,
            String overrideCode) {
        org.springframework.util.LinkedMultiValueMap<String, String> f =
                new org.springframework.util.LinkedMultiValueMap<>();
        for (var e : current.entrySet()) {
            String code = e.getKey().equals(overrideSlot)
                    ? overrideCode : e.getValue();
            f.add("slot." + e.getKey(), code);
        }
        return f;
    }

    private void cleanup() throws Exception {
        try (Connection c = ds.getConnection()) {
            for (String k : prefKeys) {
                EngineDb.exec(c,
                        "DELETE FROM shop_preferences WHERE shop_id = ?"
                        + " AND pref_key = ?", shopId(), k);
            }
            for (long id : createdAccounts) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM ledger_accounts WHERE parent_account_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM ledger_accounts WHERE ledger_account_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
            }
        }
        createdAccounts.clear();
        prefKeys.clear();
        engines.invalidate();
    }

    @Test
    void setupFormRendersLegacySlots() throws Exception {
        String html = mvc.perform(get("/accounting/setup"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("Work Order GL Account Setup"));
        // Every legacy label from the frmMCIAcct combo set appears.
        for (String label : new String[]{"Work Order Income",
                "Parts Income", "Labor Income", "Sublet Income",
                "Shop Supplies Costs", "Sales Tax", "Discounts",
                "Accounts Receivable", "Accounts Payable",
                "Parts Cost of Sales", "Checking", "Inventory Asset",
                "AP Expense"}) {
            assertTrue(html.contains(label), "missing label " + label);
        }
        // One select per ERRS slot (counted by the slot field name so
        // shared chrome cannot skew the tally).
        assertEquals(EngineHolder.slotDefaults().size(),
                countOccurrences(html, "name=\"slot."));
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int i = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            count++;
            i += needle.length();
        }
        return count;
    }

    @Test
    void overrideRoundTripAndRestore() throws Exception {
        String run = String.valueOf(System.nanoTime());
        Map<String, String> before = currentSlots();
        try {
            String code = "SU" + run;
            fixtureAccount(run, true);
            // Record every slot key the save will write.
            for (String slot : EngineHolder.slotDefaults().keySet()) {
                prefKeys.add(EngineHolder.slotPrefKey(slot));
            }
            mvc.perform(post("/accounting/setup")
                            .params(form(before, "woTotal", code)))
                    .andExpect(status().is3xxRedirection());
            // The engine now resolves woTotal to the new account.
            Map<String, String> after = engines.engine().config().slots();
            assertEquals(code, after.get("woTotal"));
            // The override persisted in shop_preferences.
            String stored = engines.engine().readTx(conn -> EngineDb
                    .querySingle(conn,
                            "SELECT pref_value FROM shop_preferences"
                            + " WHERE shop_id = ? AND pref_key = ?",
                            rs -> rs.getString(1), shopId(),
                            EngineHolder.slotPrefKey("woTotal")));
            assertEquals(code, stored);
        } finally {
            cleanup();
        }
        // Restored: the slot is back to its pre-test effective code.
        assertEquals(before.get("woTotal"),
                engines.engine().config().slots().get("woTotal"));
    }

    @Test
    void invalidBlankAndInactiveRejected() throws Exception {
        String run = String.valueOf(System.nanoTime());
        Map<String, String> before = currentSlots();
        try {
            // Inactive account: saveAccount with active=false.
            long inactive = accounting.saveAccount(null, "SUI" + run,
                    "inactive fixture " + run, "expense", null, false);
            createdAccounts.add(inactive);

            // Unknown code -> 400, nothing written.
            mvc.perform(post("/accounting/setup")
                            .params(form(before, "woTotal", "NOPE" + run)))
                    .andExpect(status().isBadRequest());
            assertEquals(0, prefCount());
            // Inactive code -> 400.
            mvc.perform(post("/accounting/setup")
                            .params(form(before, "woTotal", "SUI" + run)))
                    .andExpect(status().isBadRequest());
            assertEquals(0, prefCount());
            // Blank code -> 400.
            mvc.perform(post("/accounting/setup")
                            .params(form(before, "woTotal", "")))
                    .andExpect(status().isBadRequest());
            assertEquals(0, prefCount());
            // Slots unchanged throughout.
            assertEquals(before.get("woTotal"),
                    engines.engine().config().slots().get("woTotal"));
        } finally {
            cleanup();
        }
    }

    private int prefCount() {
        return engines.engine().readTx(conn -> EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM shop_preferences WHERE shop_id = ?"
                + " AND pref_key LIKE 'accountSlot.%'",
                rs -> rs.getInt(1), shopId()));
    }
}
