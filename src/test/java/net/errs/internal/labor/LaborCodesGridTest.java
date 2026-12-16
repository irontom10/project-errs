package net.errs.internal.labor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Labor Type Search runs on the shared list grid: 200 + grid model
 *  shape + code/title/track/taxable filters, hours range and sort
 *  assertions (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class LaborCodesGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    LaborService labor;
    @Autowired
    javax.sql.DataSource ds;

    private void cleanup(String run) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM labor_codes WHERE code LIKE"
                     + " CONCAT('GLC-%', ?)")) {
            ps.setString(1, run);
            ps.executeUpdate();
        }
    }

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/labor"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Add Labor Type"),
                "the legacy create form must survive the port");
        assertTrue(html.contains("Labor Type Search By"),
                "the legacy search bar heading must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(7, ((java.util.List<?>) model.get("columns")).size(),
                "seven grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void filtersRangesAndSortsApply() throws Exception {
        String run = String.valueOf(System.nanoTime());
        labor.createCode(new LaborService.CodeRequest("GLC-A" + run,
                "Grid Code A" + run, null, null, true, true, null));
        labor.createCode(new LaborService.CodeRequest("GLC-B" + run,
                "Grid Code B" + run, "grid fixture", new BigDecimal("1.5"),
                false, true, null));
        try {
            var filtered = labor.codePage(1, 500,
                    Map.of("f_code", run));
            assertEquals(2, filtered.total(),
                    "the code filter must match both fixtures");

            var q = labor.codePage(1, 500, Map.of("q", run));
            assertEquals(2, q.total(),
                    "the legacy code search must match both fixtures");

            var byTitle = labor.codePage(1, 500,
                    Map.of("f_title", "Grid Code A" + run));
            assertEquals(1, byTitle.total(),
                    "the title filter must match one fixture");

            // Track scope: the fixtures carry no track, so a track
            // filter must drop them out.
            String track = labor.tracks().get(0).trackId();
            assertEquals(0, labor.codePage(1, 500,
                    Map.of("f_code", run, "track", track)).total(),
                    "the track filter must drop untracked fixtures");

            // Taxable flag as Y/N text.
            assertEquals(1, labor.codePage(1, 500,
                    Map.of("f_code", run, "f_taxable", "N")).total(),
                    "the taxable filter must match the untaxed fixture");
            assertEquals(1, labor.codePage(1, 500,
                    Map.of("f_code", run, "f_taxable", "Y")).total(),
                    "the taxable filter must match the taxed fixture");

            // Inclusive hours range; null hours stay null.
            assertEquals(1, labor.codePage(1, 500,
                    Map.of("f_code", run,
                            "f_defaultHoursMin", "1.5",
                            "f_defaultHoursMax", "1.5")).total(),
                    "the inclusive hours range must contain the fixture");
            assertEquals(0, labor.codePage(1, 500,
                    Map.of("f_code", run,
                            "f_defaultHoursMin", "2")).total(),
                    "a min above every fixture hours must drop all out");

            var asc = labor.codePage(1, 500,
                    Map.of("f_code", run, "order", "code:asc"));
            assertTrue(asc.items().get(0).code().endsWith("-A" + run),
                    "code:asc must sort the fixtures A before B");
            var desc = labor.codePage(1, 500,
                    Map.of("f_code", run, "order", "code:desc"));
            assertTrue(desc.items().get(0).code().endsWith("-B" + run),
                    "code:desc must sort the fixtures B before A");
        } finally {
            cleanup(run);
        }
    }

    @Test
    void trackAssignmentOnCreateAndUpdate() throws Exception {
        String run = String.valueOf(System.nanoTime());
        String track = labor.tracks().get(0).trackId();
        long id = labor.createCode(new LaborService.CodeRequest(
                "GLC-T" + run, "Grid Track " + run, null, null, true, true,
                track));
        try {
            assertEquals(track, labor.code(id).trackId(),
                    "a create with a track must persist the track id");

            // The edit form preselects the stored track (legacy
            // frmLaborUpdate cboLaborTrackTypes parity).
            String html = mvc.perform(get("/labor/" + id))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            java.util.regex.Pattern preselected = java.util.regex.Pattern
                    .compile("<option(?=[^>]*value=\""
                            + java.util.regex.Pattern.quote(track)
                            + "\")(?=[^>]*selected)");
            assertTrue(preselected.matcher(html).find(),
                    "the codeform must preselect the stored track");

            // Update persists a changed track.
            String second = labor.tracks().get(
                    labor.tracks().size() - 1).trackId();
            labor.updateCode(id, new LaborService.CodeRequest(
                    "GLC-T" + run, "Grid Track " + run, null, null,
                    true, true, second));
            assertEquals(second, labor.code(id).trackId(),
                    "an update must persist the changed track");

            // Update clears the track when unset.
            labor.updateCode(id, new LaborService.CodeRequest(
                    "GLC-T" + run, "Grid Track " + run, null, null,
                    true, true, null));
            assertEquals(null, labor.code(id).trackId(),
                    "an update without a track must clear it");

            // Unknown track ids fail closed.
            assertThrows(net.errs.engine.ErrsException.Validation.class,
                    () -> labor.createCode(new LaborService.CodeRequest(
                            "GLC-T" + run + "X", "Grid Track X", null, null,
                            true, true, "no-such-track")));
        } finally {
            cleanup(run);
        }
    }

    @Test
    void overwidthCodeAndRateRejectedAtEntry() throws Exception {
        String run = String.valueOf(System.nanoTime());
        // labor_codes.code VARCHAR(50), title VARCHAR(200): overflow
        // is a Validation (QA F4), never a database Invariant.
        assertThrows(ErrsException.Validation.class, () -> labor.createCode(
                new LaborService.CodeRequest("K".repeat(51), "T", null,
                        null, null, null, null)));
        assertThrows(ErrsException.Validation.class, () -> labor.createCode(
                new LaborService.CodeRequest("GLW-" + run, "T".repeat(201),
                        null, null, null, null, null)));
        // default_hours DECIMAL(10,3) overflow
        assertThrows(ErrsException.Validation.class, () -> labor.createCode(
                new LaborService.CodeRequest("GLW-" + run, "T", null,
                        new BigDecimal("1e20"), null, null, null)));
        // exactly at width accepted (QA F4 contract): code 50,
        // title 200, hours 9999999.999 (7+3 = DECIMAL(10,3) width)
        String code = "GLX-" + run;
        code = code + "X".repeat(50 - code.length());
        long id = labor.createCode(new LaborService.CodeRequest(code,
                "T".repeat(200), null, new BigDecimal("9999999.999"),
                null, null, null));
        try {
            String level;
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "SELECT code FROM price_levels WHERE shop_id = ?"
                         + " ORDER BY price_level_id LIMIT 1")) {
                ps.setLong(1, 363L);
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "dev shop needs one price level");
                    level = rs.getString(1);
                }
            }
            // hourly_rate DECIMAL(19,4): overflow is a Validation,
            // exactly-at-width is accepted.
            assertThrows(ErrsException.Validation.class, () ->
                    labor.putPrice(id, level, new BigDecimal("1e30")));
            labor.putPrice(id, level, new BigDecimal("999999999999999.9999"));
        } finally {
            try (Connection c = ds.getConnection()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM labor_prices WHERE labor_code_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM labor_codes WHERE labor_code_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
            }
        }
    }
}