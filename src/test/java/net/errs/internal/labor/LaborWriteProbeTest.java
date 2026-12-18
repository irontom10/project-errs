package net.errs.internal.labor;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.internal.labor.LaborService.CodeRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/** QA probe battery (fx-probe-labor-writes): the labor module's WRITE
 *  surface — labor codes (create/update), labor track types (add) and
 *  labor prices (upsert) — on both the page/form routes
 *  ({@code POST /labor/codes}, {@code POST /labor/tracks},
 *  {@code POST /labor/{id}}, {@code POST /labor/prices}) and the REST
 *  API ({@code POST /api/v1/labor/codes},
 *  {@code PUT /api/v1/labor/codes/{id}},
 *  {@code POST /api/v1/labor/prices}), probed through the defect-class
 *  lens (references/defect-classes.md):
 *
 *  <ul>
 *   <li><b>F4 width caps</b> — labor_codes.code VARCHAR(50) and
 *       title VARCHAR(200) (CHARACTERS), labor_codes.description TEXT
 *       (BYTES under utf8mb4 — 65535, so a char-count cap still lets
 *       CJK through), default_hours DECIMAL(10,3),
 *       labor_prices.hourly_rate DECIMAL(19,4),
 *       labor_track_types.track_id/description VARCHAR(50). Schema
 *       widths are identical on both profiles (portable-v1.sql ==
 *       live MySQL, verified 2026-12-18). Every over-width input must
 *       be a labelled 400, never a MySQL 1406/1264 surfacing as
 *       Invariant 500, and never a silent truncation. Exactly-at-width
 *       stays accepted (QA-3).</li>
 *   <li><b>F7 FK reference existence</b> — nonexistent labor-code ref
 *       on a price, nonexistent price-level code, nonexistent track
 *       ref on a code, nonexistent id on update, garbage/overflow
 *       numeric ids. Existence failures must be Validation 400 (or
 *       the documented 404/409), never an FK-violation Invariant
 *       500.</li>
 *   <li><b>F9 garbage parse</b> — non-numeric/NaN numbers on
 *       defaultHours/hourlyRate, missing required params. Labelled
 *       400, never an uncaught parse exception 500. The write surface
 *       carries NO date fields (dates live on the GET-only
 *       commissions filter), so garbage-date probes are N/A here.</li>
 *   <li><b>Duplicates/state</b> — duplicate labor code 409 (page +
 *       API + unique key), update onto another code's code 409,
 *       idempotent price upsert.</li>
 *  </ul>
 *
 * <p>Already-covered surface is cited, not re-probed: labor READ
 * grids + sorts (QA-OPS: /labor, /labor/tracks, /labor/prices,
 * /labor/employees), employee-module writes (QA-OFFICE QA-6),
 * service-level width caps + track assignment (LaborCodesGridTest),
 * track/price/employee/commission grids (LaborTrackGridTest,
 * LaborPricesGridTest, LaborEmployeeGridTest,
 * LaborCommissionPageTest/SummaryTest), AutosImport labor types
 * (import DONE — untouched).
 *
 * <p>Fixture hygiene: labor_codes is a GLOBAL table (no shop_id) and
 * labor_track_types/labor_prices hang off shop 363's price levels —
 * the TestEnv shop-closure helpers do not cover this trio and
 * deleteShopFixtures(363) would wipe the HIST shop, so fixtures are
 * tracked by id and deleted id-scoped in @AfterEach (the
 * AccountingWriteProbeTest ledger-account pattern and the
 * LaborCodesGridTest labor-code cleanup): labor_prices by
 * labor_code_id first, then labor_codes by labor_code_id, then
 * labor_track_types by the (shop_id, track_id) PK. Unique FXL-/
 * nanoTime tokens; never a name sweep; rejected writes are asserted
 * to leave zero residue.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class LaborWriteProbeTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    DataSource ds;
    @Autowired
    LaborService labor;
    @Autowired
    ShopContext shop;

    private final List<Long> plantedCodes = new ArrayList<>();
    private final List<String> plantedTracks = new ArrayList<>();

    @AfterEach
    void cleanup() throws Exception {
        try (Connection c = ds.getConnection()) {
            for (long id : plantedCodes) {
                EngineDb.exec(c, "DELETE FROM labor_prices"
                        + " WHERE labor_code_id = ?", id);
                EngineDb.exec(c, "DELETE FROM labor_codes"
                        + " WHERE labor_code_id = ?", id);
            }
            plantedCodes.clear();
            long shopId = shop.shopId();
            for (String t : plantedTracks) {
                EngineDb.exec(c, "DELETE FROM labor_track_types"
                        + " WHERE shop_id = ? AND track_id = ?", shopId, t);
            }
            plantedTracks.clear();
        }
    }

    // ---- helpers --------------------------------------------------

    private String run() {
        return String.valueOf(System.nanoTime());
    }

    /** First price level code of the served shop (form select
     *  source; the dev shop always has one — LaborCodesGridTest
     *  asserts the same). */
    private String levelCode() {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT code FROM price_levels WHERE shop_id = ?"
                    + " ORDER BY price_level_id LIMIT 1",
                    rs -> rs.getString(1), shop.shopId());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Plant a labor code through the API; returns its id (tracked
     *  for id-scoped cleanup). */
    private long plantCode(String code, String title) throws Exception {
        long id = apiCreate(code, title, null, null);
        return id;
    }

    private long apiCreate(String code, String title, String description,
                           String defaultHours) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("title", title);
        if (description != null) {
            m.put("description", description);
        }
        if (defaultHours != null) {
            m.put("defaultHours", defaultHours);
        }
        m.put("taxable", true);
        m.put("active", true);
        String json = mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(m)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(json.replaceAll(".*\"id\":(\\d+).*", "$1"));
        plantedCodes.add(id);
        return id;
    }

    private String track(String suffix) {
        String id = "FXLT-" + run() + suffix;
        plantedTracks.add(id);
        return id;
    }

    private long countCodes(String code) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM labor_codes WHERE code = ?",
                    rs -> rs.getLong(1), code);
            return n == null ? 0 : n;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long countPrices(long codeId) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM labor_prices"
                    + " WHERE labor_code_id = ?",
                    rs -> rs.getLong(1), codeId);
            return n == null ? 0 : n;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- happy paths ------------------------------------------------

    @Test
    void pageCreateThenDetailRendersAndPageUpdatePersists()
            throws Exception {
        String r = run();
        String trk = track("A");
        mvc.perform(post("/labor/tracks")
                .param("trackId", trk)
                .param("description", "fx probe track " + r))
                .andExpect(status().is3xxRedirection());

        String code = "FXLC" + r;
        mvc.perform(post("/labor/codes")
                .param("code", code)
                .param("title", "fx probe code " + r)
                .param("description", "fx probe description")
                .param("defaultHours", "1.5")
                .param("taxable", "on")
                .param("active", "on")
                .param("track", trk))
                .andExpect(status().is3xxRedirection());
        assertEquals(1, countCodes(code), "the page create planted one row");

        // Detail page renders the planted code (codeform).
        long id = codeId(code);
        plantedCodes.add(id);
        String html = mvc.perform(get("/labor/" + id))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("fx probe code " + r),
                "the detail form must render the planted title");
        assertTrue(html.contains("fx probe description"),
                "the detail form must render the planted description");

        // Page update persists a changed title + cleared track.
        mvc.perform(post("/labor/" + id)
                .param("code", code)
                .param("title", "fx probe renamed " + r)
                .param("defaultHours", "2.25"))
                .andExpect(status().is3xxRedirection());
        LaborService.CodeRow row = labor.code(id);
        assertEquals("fx probe renamed " + r, row.title());
        assertEquals(0, row.defaultHours().compareTo(new BigDecimal("2.25")));
        assertEquals(null, row.trackId(),
                "an update without a track param must clear it");
    }

    @Test
    void apiCreateUpdateAndSearchCodes() throws Exception {
        String r = run();
        String code = "FXLA" + r;
        long id = apiCreate(code, "fx probe api code " + r,
                "api description", "3.5");
        LaborService.CodeRow row = labor.code(id);
        assertEquals(code, row.code());
        assertEquals("api description", row.description());
        assertEquals(0, row.defaultHours().compareTo(new BigDecimal("3.5")));
        assertTrue(row.taxable());
        assertTrue(row.active());

        // PUT updates every mutable field.
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("title", "fx probe api renamed " + r);
        m.put("description", null);
        m.put("defaultHours", "0");
        m.put("taxable", false);
        m.put("active", false);
        mvc.perform(put("/api/v1/labor/codes/" + id)
                .contentType("application/json")
                .content(mapper.writeValueAsString(m)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        row = labor.code(id);
        assertEquals("fx probe api renamed " + r, row.title());
        assertEquals(null, row.description());
        assertEquals(0, row.defaultHours().compareTo(BigDecimal.ZERO));
        assertEquals(false, row.taxable());
        assertEquals(false, row.active());

        // The code search surfaces the planted row.
        String json = mvc.perform(get("/api/v1/labor/codes")
                .param("q", code))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(json.contains(code), "search must surface the code");
    }

    @Test
    void trackAddDuplicateAndEmptyRejected() throws Exception {
        String r = run();
        String trk = track("B");
        mvc.perform(post("/labor/tracks")
                .param("trackId", trk)
                .param("description", "fx probe track " + r))
                .andExpect(status().is3xxRedirection());
        // Duplicate track id -> 409 (schema PK shop_id+track_id).
        mvc.perform(post("/labor/tracks")
                .param("trackId", trk)
                .param("description", "again"))
                .andExpect(status().isConflict());
        // Empty id / empty description -> 400 labelled (page routes
        // render the error window: kind + message assertions).
        mvc.perform(post("/labor/tracks")
                .param("trackId", "  ")
                .param("description", "x"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        containsString("Validation")))
                .andExpect(content().string(
                        containsString("track id required")));
        mvc.perform(post("/labor/tracks")
                .param("trackId", "FXLE" + r)
                .param("description", ""))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        containsString("track description required")));
    }

    @Test
    void priceUpsertPageAndApiAreIdempotent() throws Exception {
        String r = run();
        String code = "FXLP" + r;
        long id = plantCode(code, "fx probe price code " + r);
        String level = levelCode();

        // Page upsert.
        mvc.perform(post("/labor/prices")
                .param("laborCodeId", String.valueOf(id))
                .param("levelCode", level)
                .param("hourlyRate", "50.25"))
                .andExpect(status().is3xxRedirection());
        assertEquals(1, countPrices(id));
        // Identical resubmission stays identical (idempotent upsert).
        mvc.perform(post("/labor/prices")
                .param("laborCodeId", String.valueOf(id))
                .param("levelCode", level)
                .param("hourlyRate", "50.25"))
                .andExpect(status().is3xxRedirection());
        assertEquals(1, countPrices(id), "the upsert must not stack rows");

        // API upsert at a different rate overwrites the same row.
        mvc.perform(post("/api/v1/labor/prices")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "laborCodeId", id,
                        "levelCode", level,
                        "hourlyRate", "55"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertEquals(1, countPrices(id));
        BigDecimal rate = rateOf(id, level);
        assertEquals(0, rate.compareTo(new BigDecimal("55.0000")),
                "the upsert must overwrite the stored rate");

        // The prices grid read surfaces the planted rate (smoke only —
        // the grid battery is QA-OPS-covered).
        String json = mvc.perform(get("/api/v1/labor/prices")
                .param("q", code))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(json.contains(code), "prices search must surface code");
    }

    private long codeId(String code) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT labor_code_id FROM labor_codes WHERE code = ?",
                    rs -> rs.getLong(1), code);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private BigDecimal rateOf(long codeId, String level) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT lp.hourly_rate FROM labor_prices lp"
                    + " JOIN price_levels pl ON pl.price_level_id ="
                    + " lp.price_level_id"
                    + " WHERE lp.labor_code_id = ? AND pl.code = ?",
                    rs -> rs.getBigDecimal(1), codeId, level);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- F4: VARCHAR widths (code/title/track) ----------------------

    @Test
    void apiCodeAndTitleWidthBounds() throws Exception {
        String r = run();
        // code VARCHAR(50) / title VARCHAR(200): over-width is a
        // labelled 400 (existing cap — pinned at the HTTP surface).
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "C".repeat(51), "title", "x"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("labor code")));
        assertEquals(0, countCodes("C".repeat(51)),
                "the over-width code left no row");
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "FXLW" + r, "title", "T".repeat(201)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("title")));
        // Exactly-at-width stays accepted (QA-3 contract).
        String code = "FXLX" + r;
        code = code + "X".repeat(50 - code.length());
        String title = "T".repeat(200);
        long id = apiCreate(code, title, null, null);
        assertEquals(title, labor.code(id).title());
    }

    @Test
    void pageCodeAndTitleWidthBounds() throws Exception {
        String r = run();
        mvc.perform(post("/labor/codes")
                .param("code", "C".repeat(51))
                .param("title", "x"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        containsString("labor code too long")));
        mvc.perform(post("/labor/codes")
                .param("code", "FXLW" + r)
                .param("title", "T".repeat(201)))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        containsString("labor title too long")));
        assertEquals(0, countCodes("C".repeat(51)));
    }

    @Test
    void trackWidthBounds() throws Exception {
        String r = run();
        // labor_track_types.track_id / description VARCHAR(50).
        // Over-width inserts are rejected before any write: nothing
        // to track for cleanup.
        mvc.perform(post("/labor/tracks")
                .param("trackId", "T".repeat(51))
                .param("description", "x"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        containsString("track id too long")));
        mvc.perform(post("/labor/tracks")
                .param("trackId", "FXLT" + r)
                .param("description", "D".repeat(51)))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        containsString("track description too long")));
        // Exactly-at-width accepted.
        String id50 = "T".repeat(50);
        String desc50 = "D".repeat(50);
        plantedTracks.add(id50);
        mvc.perform(post("/labor/tracks")
                .param("trackId", id50)
                .param("description", desc50))
                .andExpect(status().is3xxRedirection());
    }

    // ---- F4: TEXT description (BYTE width) ---------------------------

    @Test
    void apiDescriptionOverTextBytesIs400() throws Exception {
        String r = run();
        String code = "FXLD" + r;
        // labor_codes.description is TEXT: 65535 BYTES under utf8mb4.
        // 65536 ASCII bytes over the width must be a labelled 400,
        // never a MySQL 1406 Invariant 500, and must leave no row.
        String over = "x".repeat(65536);
        assertEquals(65536,
                over.getBytes(StandardCharsets.UTF_8).length);
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", code, "title", "fx desc probe",
                        "description", over))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("description")));
        assertEquals(0, countCodes(code),
                "the over-width description left no row");
    }

    @Test
    void apiDescriptionCjkOverTextBytesIs400() throws Exception {
        String r = run();
        // Byte-vs-char isolation: 21845 CJK chars = 65535 bytes; +1
        // ASCII = 65536 bytes but only 21846 CHARACTERS — a char-count
        // cap would let this through.
        String code = "FXLK" + r;
        String over = "\u6f22".repeat(21845) + "X";
        assertEquals(65536,
                over.getBytes(StandardCharsets.UTF_8).length);
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", code, "title", "fx desc probe",
                        "description", over))))
                .andExpect(status().isBadRequest());
        assertEquals(0, countCodes(code));
    }

    @Test
    void apiDescriptionExactlyAtTextWidthAccepted() throws Exception {
        String r = run();
        // Exactly-at-width contract (QA-3): 21845 CJK chars = 65535
        // bytes fit TEXT and must persist + round-trip intact.
        String code = "FXLE" + r;
        String desc = "\u6f22".repeat(21845);
        long id = apiCreate(code, "fx desc at width", desc, null);
        assertEquals(desc, labor.code(id).description(),
                "the exactly-at-width description must round-trip");
    }

    @Test
    void pageDescriptionOverTextBytesIs400() throws Exception {
        String r = run();
        String code = "FXLDP" + r;
        mvc.perform(post("/labor/codes")
                .param("code", code)
                .param("title", "fx page desc probe")
                .param("description", "x".repeat(65536)))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("Validation")))
                .andExpect(content().string(
                        containsString("description")));
        assertEquals(0, countCodes(code));
        // The update path shares the sink (requireCode passes, the
        // UPDATE hits 1406 without the cap).
        long id = plantCode("FXLDU" + r, "fx update desc probe");
        mvc.perform(post("/labor/" + id)
                .param("code", "FXLDU" + r)
                .param("title", "fx update desc probe")
                .param("description", "x".repeat(65536)))
                .andExpect(status().isBadRequest());
        LaborService.CodeRow untouched = labor.code(id);
        assertEquals("fx update desc probe", untouched.title(),
                "the rejected update must not touch the row");
        assertNotEquals("x".repeat(65536), untouched.description(),
                "the rejected update must not store the over-width desc");
    }

    // ---- F4: DECIMAL widths ------------------------------------------

    @Test
    void decimalWidthBounds() throws Exception {
        String r = run();
        long id = plantCode("FXLH" + r, "fx decimal probe");
        // default_hours DECIMAL(10,3): 7 integer digits max.
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "FXLHO" + r, "title", "x",
                        "defaultHours", "1e20"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("default hours")));
        assertEquals(0, countCodes("FXLHO" + r));
        // Negative default hours -> 400 (schema allows NULL only).
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "FXLHN" + r, "title", "x",
                        "defaultHours", "-1"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("default hours")));
        assertEquals(0, countCodes("FXLHN" + r));
        // Exactly-at-width hours accepted (already service-pinned in
        // LaborCodesGridTest; pinned here at the HTTP surface).
        long wide = apiCreate("FXLHW" + r, "fx hours at width", null,
                "9999999.999");
        assertEquals(0, labor.code(wide).defaultHours()
                .compareTo(new BigDecimal("9999999.999")));

        // labor_prices.hourly_rate DECIMAL(19,4): overflow 400.
        mvc.perform(post("/api/v1/labor/prices")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "laborCodeId", id,
                        "levelCode", levelCode(),
                        "hourlyRate", "1e30"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("hourly rate")));
        assertEquals(0, countPrices(id),
                "the overflow rate left no price row");
        // Negative rate -> 400.
        mvc.perform(post("/api/v1/labor/prices")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "laborCodeId", id,
                        "levelCode", levelCode(),
                        "hourlyRate", "-0.01"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("hourly rate")));
        assertEquals(0, countPrices(id));
    }

    // ---- F7: FK reference existence -----------------------------------

    @Test
    void priceNonexistentRefsAre400() throws Exception {
        String r = run();
        long id = plantCode("FXLF" + r, "fx f7 probe");
        // Nonexistent labor code on a price -> 400 labelled, never an
        // FK-violation 500 (fk_labor_price_code).
        mvc.perform(post("/api/v1/labor/prices")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "laborCodeId", 999999999L,
                        "levelCode", levelCode(),
                        "hourlyRate", "10"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("labor code")));
        // Null laborCodeId -> 400 (API guard).
        mvc.perform(post("/api/v1/labor/prices")
                .contentType("application/json")
                .content("{\"levelCode\":\"" + levelCode()
                        + "\",\"hourlyRate\":10}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("laborCodeId")));
        // Unknown price level code -> 400.
        mvc.perform(post("/api/v1/labor/prices")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "laborCodeId", id,
                        "levelCode", "NO-SUCH-LEVEL",
                        "hourlyRate", "10"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("price level")));
        assertEquals(0, countPrices(id),
                "no rejected price wrote against the real code");
        // Page surface: same guards.
        mvc.perform(post("/labor/prices")
                .param("laborCodeId", "999999999")
                .param("levelCode", levelCode())
                .param("hourlyRate", "10"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/labor/prices")
                .param("laborCodeId", String.valueOf(id))
                .param("levelCode", "NO-SUCH-LEVEL")
                .param("hourlyRate", "10"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void codeNonexistentTrackIs400() throws Exception {
        String r = run();
        // trackOrNull: a set track id must exist for the shop
        // (labor_codes.track_id has no FK — legacy tolerated
        // unresolved refs — so the service guards existence).
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "FXLT2" + r, "title", "fx track probe",
                        "trackId", "no-such-track-" + r))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("track")));
        assertEquals(0, countCodes("FXLT2" + r));
        // Page surface + the update path share the guard.
        mvc.perform(post("/labor/codes")
                .param("code", "FXLT3" + r)
                .param("title", "fx track probe")
                .param("track", "no-such-track-" + r))
                .andExpect(status().isBadRequest());
        long id = plantCode("FXLT4" + r, "fx track update probe");
        mvc.perform(put("/api/v1/labor/codes/" + id)
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "FXLT4" + r, "title", "fx track update",
                        "trackId", "no-such-track-" + r))))
                .andExpect(status().isBadRequest());
        assertEquals(null, labor.code(id).trackId(),
                "the rejected update must not touch the row");
    }

    @Test
    void updateNonexistentCodeIs400AndGetIs404() throws Exception {
        // POST /labor/{id} + PUT /api/v1/labor/codes/{id} on a
        // nonexistent id -> Validation 400 (requireCode); the GET
        // detail route answers NotFound 404 (documented contract).
        mvc.perform(post("/labor/999999999")
                .param("code", "X")
                .param("title", "X"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("Validation")))
                .andExpect(content().string(
                        containsString("unknown labor code id")));
        mvc.perform(put("/api/v1/labor/codes/999999999")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "X", "title", "X"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("labor code")));
        mvc.perform(get("/labor/999999999"))
                .andExpect(status().isNotFound());
    }

    @Test
    void garbageAndOverflowPathIds() throws Exception {
        // Digit-regex path variables: non-numeric ids do not match the
        // route -> 404 (no handler), never a 500.
        mvc.perform(get("/labor/abc"))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/labor/codes/abc")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "X", "title", "X"))))
                .andExpect(status().isNotFound());
        // Well-formed digits beyond long range -> type-mismatch 400.
        mvc.perform(post("/labor/99999999999999999999")
                .param("code", "X")
                .param("title", "X"))
                .andExpect(status().isBadRequest());
        // Non-numeric form id -> type-mismatch 400 (never 500).
        mvc.perform(post("/labor/prices")
                .param("laborCodeId", "abc")
                .param("levelCode", levelCode())
                .param("hourlyRate", "10"))
                .andExpect(status().isBadRequest());
    }

    // ---- F9: garbage numbers / missing params -------------------------

    @Test
    void apiGarbageNumbersAre400() throws Exception {
        String r = run();
        long id = plantCode("FXLG" + r, "fx f9 probe");
        for (String bad : new String[] { "abc", "NaN", "12,50" }) {
            mvc.perform(post("/api/v1/labor/codes")
                    .contentType("application/json")
                    .content(mapper.writeValueAsString(Map.of(
                            "code", "FXLGB" + r, "title", "x",
                            "defaultHours", bad))))
                    .andExpect(status().isBadRequest());
            assertEquals(0, countCodes("FXLGB" + r),
                    "the garbage-hours code left no row: " + bad);
        }
        // JSON number literals: NaN is not valid JSON (malformed 400);
        // an exponent overflow is parsed then width-rejected.
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content("{\"code\":\"FXLGN" + r
                        + "\",\"title\":\"x\",\"defaultHours\":NaN}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content("{\"code\":\"FXLGO" + r
                        + "\",\"title\":\"x\",\"defaultHours\":1e999}"))
                .andExpect(status().isBadRequest());
        // Garbage rate on the price upsert.
        for (String bad : new String[] { "abc", "NaN", "12,50" }) {
            mvc.perform(post("/api/v1/labor/prices")
                    .contentType("application/json")
                    .content(mapper.writeValueAsString(Map.of(
                            "laborCodeId", id,
                            "levelCode", levelCode(),
                            "hourlyRate", bad))))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, countPrices(id));
    }

    @Test
    void pageGarbageNumbersAre400() throws Exception {
        String r = run();
        long id = plantCode("FXLGP" + r, "fx page f9 probe");
        // dec(): non-numeric defaultHours -> labelled 400.
        mvc.perform(post("/labor/codes")
                .param("code", "FXLGQ" + r)
                .param("title", "x")
                .param("defaultHours", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        containsString("invalid number: abc")));
        assertEquals(0, countCodes("FXLGQ" + r));
        // Blank hours are valid (null default).
        mvc.perform(post("/labor/codes")
                .param("code", "FXLGR" + r)
                .param("title", "fx blank hours")
                .param("defaultHours", ""))
                .andExpect(status().is3xxRedirection());
        long blankId = codeId("FXLGR" + r);
        plantedCodes.add(blankId);
        assertEquals(null, labor.code(blankId).defaultHours());
        // Garbage rate on the price form -> 400; blank rate -> 400
        // ("hourly rate required").
        mvc.perform(post("/labor/prices")
                .param("laborCodeId", String.valueOf(id))
                .param("levelCode", levelCode())
                .param("hourlyRate", "abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/labor/prices")
                .param("laborCodeId", String.valueOf(id))
                .param("levelCode", levelCode())
                .param("hourlyRate", ""))
                .andExpect(status().isBadRequest());
        assertEquals(0, countPrices(id));
    }

    @Test
    void missingRequiredInputsAre400() throws Exception {
        String r = run();
        // Missing required form params -> 400 (ServletRequestBinding
        // is an ErrorResponse), never a 500.
        mvc.perform(post("/labor/codes")
                .param("title", "x"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/labor/tracks")
                .param("description", "x"))
                .andExpect(status().isBadRequest());
        // API: empty body and empty object -> 400 (malformed /
        // "labor code required").
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("labor code")));
        // Blank code/title through the API -> 400 labelled.
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "  ", "title", "x"))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", "FXLB" + r, "title", " "))))
                .andExpect(status().isBadRequest());
    }

    // ---- duplicates / state -------------------------------------------

    @Test
    void duplicateCodesAre409AndUpsertStaysOneRow() throws Exception {
        String r = run();
        String code = "FXLXD" + r;
        plantCode(code, "fx dup probe");
        // API duplicate -> 409.
        mvc.perform(post("/api/v1/labor/codes")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", code, "title", "again"))))
                .andExpect(status().isConflict());
        // Page duplicate -> 409.
        mvc.perform(post("/labor/codes")
                .param("code", code)
                .param("title", "again"))
                .andExpect(status().isConflict());
        assertEquals(1, countCodes(code));
        // Update onto ANOTHER existing code -> 409 (unique key), the
        // original row untouched.
        String other = "FXLXO" + r;
        long otherId = plantCode(other, "fx dup other");
        mvc.perform(put("/api/v1/labor/codes/" + otherId)
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", code, "title", "collision"))))
                .andExpect(status().isConflict());
        assertEquals(other, labor.code(otherId).code(),
                "the collided update must not rename the row");
    }

    // ---- read smoke (grids are QA-OPS-covered; smoke only) ------------

    @Test
    void apiReadEndpointsSmoke() throws Exception {
        mvc.perform(get("/api/v1/labor/codes"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/labor/prices"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/labor/employees"))
                .andExpect(status().isOk());
        // Garbage page/size on the list endpoint -> 400 (type mismatch).
        mvc.perform(get("/api/v1/labor/codes")
                .param("page", "abc"))
                .andExpect(status().isBadRequest());
    }
}