package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Chart of accounts maintenance (legacy "Update Chart of Accounts"
 *  dialog): create/edit round-trip, validation, duplicate code,
 *  parent cycle + foreign-shop guards, shop isolation, API surface.
 *  Fixtures are deleted by id in finally blocks — the shared
 *  disposable DB persists across runs. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class GlChartEditTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;
    @Autowired
    javax.sql.DataSource ds;

    private final List<Long> created = new ArrayList<>();

    private long save(String code, String name, String type,
                      Long parentId, boolean active) throws Exception {
        long id = accounting.saveAccount(null, code, name, type,
                parentId, active);
        created.add(id);
        return id;
    }

    private void cleanup() throws Exception {
        try (Connection c = ds.getConnection()) {
            for (long id : created) {
                // children first (fixtures were created parent-last)
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM ledger_accounts"
                        + " WHERE parent_account_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM ledger_accounts"
                        + " WHERE ledger_account_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
            }
        }
        created.clear();
    }

    /** One ledger account of a planted foreign shop: TestEnv.newEnv
     *  seeds every new shop with a full chart, so the foreign-shop
     *  guards never read ambient data (fx-fix-scoping-tests). */
    private long accountOf(long shopId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT ledger_account_id FROM ledger_accounts"
                     + " WHERE shop_id = ? ORDER BY ledger_account_id"
                     + " LIMIT 1")) {
            ps.setLong(1, shopId);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next(), "the planted foreign shop has accounts");
                return rs.getLong(1);
            }
        }
    }

    @Test
    void createEditRoundTrip() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            String code = "CE" + run;
            mvc.perform(post("/accounting/chart")
                            .param("code", code)
                            .param("name", "chart fixture " + run)
                            .param("type", "expense"))
                    .andExpect(status().is3xxRedirection());
            // The account shows in the served shop's chart.
            var row = accounting.chart().stream()
                    .filter(m -> code.equals(m.get("code")))
                    .findFirst().orElse(null);
            assertNotNull(row, "the new account must appear in the chart");
            assertEquals("chart fixture " + run, row.get("name"));
            assertEquals("expense", row.get("type"));
            assertEquals(true, row.get("active"));
            // Edit: rename + retype + deactivate.
            long id = ((Number) row.get("id")).longValue();
            created.add(id);
            mvc.perform(post("/accounting/chart")
                            .param("id", String.valueOf(id))
                            .param("code", code)
                            .param("name", "renamed " + run)
                            .param("type", "revenue")
                            .param("active", "off"))
                    .andExpect(status().is3xxRedirection());
            var edited = accounting.accountForEdit(id);
            assertNotNull(edited);
            assertEquals("renamed " + run, edited.get("name"));
            assertEquals("revenue", edited.get("type"));
            assertEquals(false, edited.get("active"));
            // The edit form preselects the account.
            String html = mvc.perform(
                            get("/accounting/chart/" + id + "/edit"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(html.contains("Chart of Accounts Edit"));
            assertTrue(html.contains("renamed " + run));
        } finally {
            cleanup();
        }
    }

    @Test
    void invalidInputAndDuplicateCodeRejected() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            mvc.perform(post("/accounting/chart")
                            .param("code", "")
                            .param("name", "x")
                            .param("type", "expense"))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/accounting/chart")
                            .param("code", "CE" + run)
                            .param("name", "x")
                            .param("type", "checking"))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/accounting/chart")
                            .param("code", "CE" + run)
                            .param("name", "")
                            .param("type", "expense"))
                    .andExpect(status().isBadRequest());
            long first = save("CE" + run, "dup fixture " + run,
                    "expense", null, true);
            // Duplicate code within the shop: 409, first row untouched.
            mvc.perform(post("/accounting/chart")
                            .param("code", "CE" + run)
                            .param("name", "imposter " + run)
                            .param("type", "expense"))
                    .andExpect(status().isConflict());
            assertEquals("dup fixture " + run,
                    accounting.accountForEdit(first).get("name"));
            // Editing the same account with its own code is allowed.
            mvc.perform(post("/accounting/chart")
                            .param("id", String.valueOf(first))
                            .param("code", "CE" + run)
                            .param("name", "dup fixture renamed " + run)
                            .param("type", "expense"))
                    .andExpect(status().is3xxRedirection());
        } finally {
            cleanup();
        }
    }

    @Test
    void parentGuardsAndShopIsolation() throws Exception {
        String run = String.valueOf(System.nanoTime());
        // The foreign-shop floor is PLANTED by the test (random shop
        // id + seeded chart), never read from ambient data.
        TestEnv.Env foreign = TestEnv.newEnv();
        try {
            long parent = save("CP" + run + "A", "parent fixture " + run,
                    "asset", null, true);
            long child = save("CP" + run + "B", "child fixture " + run,
                    "asset", parent, true);
            // Cycle: reparenting the parent under its own child.
            mvc.perform(post("/accounting/chart")
                            .param("id", String.valueOf(parent))
                            .param("code", "CP" + run + "A")
                            .param("name", "parent fixture " + run)
                            .param("type", "asset")
                            .param("parentId", String.valueOf(child)))
                    .andExpect(status().isBadRequest());
            // Self-parent.
            mvc.perform(post("/accounting/chart")
                            .param("id", String.valueOf(parent))
                            .param("code", "CP" + run + "A")
                            .param("name", "parent fixture " + run)
                            .param("type", "asset")
                            .param("parentId", String.valueOf(parent)))
                    .andExpect(status().isBadRequest());
            // Foreign-shop parent (planted above): 400.
            long foreignAccount = accountOf(foreign.handles().shopId());
            mvc.perform(post("/accounting/chart")
                            .param("code", "CF" + run)
                            .param("name", "foreign parent " + run)
                            .param("type", "asset")
                            .param("parentId", String.valueOf(foreignAccount)))
                    .andExpect(status().isBadRequest());
            // Editing the foreign shop's account: 404 (shop isolation).
            mvc.perform(get("/accounting/chart/" + foreignAccount + "/edit"))
                    .andExpect(status().isNotFound());
        } finally {
            TestEnv.closeAll(foreign);
            cleanup();
        }
    }

    @Test
    void apiSurfaceSavesAndLists() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            String code = "CA" + run;
            String body = "{\"code\":\"" + code
                    + "\",\"name\":\"api fixture " + run
                    + "\",\"type\":\"liability\"}";
            String json = mvc.perform(post("/api/v1/accounting/chart")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").exists())
                    .andReturn().getResponse().getContentAsString();
            long id = Long.parseLong(json.replaceAll(".*\"id\":(\\d+).*", "$1"));
            created.add(id);
            var row = accounting.chart().stream()
                    .filter(m -> code.equals(m.get("code")))
                    .findFirst().orElse(null);
            assertNotNull(row, "the API-created account must list");
            assertEquals("liability", row.get("type"));
        } finally {
            cleanup();
        }
    }
}
