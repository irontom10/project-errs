package net.errs.internal.workorder;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.TestEnv;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * QA probe fx-probe-wo-aux-surfaces: the WO-adjacent writable cluster
 * that the route inventory left unprobed — the standard-recommendations
 * library CRUD (frmStrdRec / frmStrdRecQL), the tickets tabs + splash +
 * legacy tab redirects (opentickets.png / owo*.png), and the OC
 * (counter-sales) customer forms (frmOCCustomerAdd / frmOCCustomerEdit,
 * corpus 2645-2651). Edge classes per references/defect-classes.md:
 * F4 width caps, F7 FK reference existence, F9 garbage date/number
 * parse, F8 typed-binding divergence on the ticket tab/filter params.
 * Happy paths first, then every edge asserts the contract: 400
 * Validation with a labelled message — never 500 Invariant/Illegal-
 * Argument, never silent truncation. Fixtures plant in the serving
 * shop and are removed through the TestEnv scope helpers (fixture
 * hygiene, fx-fix-fixture-hygiene); ids are tracked, never swept by
 * name. The CustomerService battery itself is QA-7's — this class
 * probes the OC page WIRING and hands customer-domain defects over.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WoAuxSurfacesProbeTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;
    @Autowired
    CustomerService customers;

    /** Planted fixture ids (cleanup scope; recorded per hygiene). */
    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> recIds = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        long[] ids = new long[custIds.size()];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = custIds.get(i);
        }
        TestEnv.deleteCustomerFixtures(ds, ids);
        custIds.clear();
        for (long id : recIds) {
            exec("DELETE FROM standard_recommendations"
                    + " WHERE recommendation_id = ?", id);
        }
        recIds.clear();
    }

    // ---- fixture helpers ------------------------------------------------

    private void exec(String sql, Object... args) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long insertKey(String sql, Object... args) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql,
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (var rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String token(String prefix) {
        return prefix + Long.toString(System.nanoTime(), 36);
    }

    /** Plant a shop-363 business customer through the service (the
     *  OC form's own write path) and track it for cleanup. */
    private long plantOc(String company, String type, String source) {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "business");
        f.put("companyName", company);
        if (type != null) {
            f.put("customerType", type);
        }
        if (source != null) {
            f.put("customerSource", source);
        }
        long id = customers.create(f);
        custIds.add(id);
        return id;
    }

    /** One completed OC work order with a single unpaid invoice —
     *  the counter tab's row shape (OC number, completed/invoiced/
     *  closed status, latest non-void invoice with a balance). */
    private void plantCounterWo(long customerId, String token) {
        long wo = insertKey("INSERT INTO work_orders (shop_id,"
                + " work_order_number, customer_id, status, received_at,"
                + " completed_at) VALUES (?, ?, ?, 'completed',"
                + " NOW(6), NOW(6))", shop.shopId(), token, customerId);
        insertKey("INSERT INTO invoices (shop_id, customer_id,"
                + " work_order_id, invoice_number, status, subtotal,"
                + " tax_amount, total_amount) VALUES (?, ?, ?, ?,"
                + " 'issued', 100.00, 0.00, 100.00)",
                shop.shopId(), customerId, wo, token + "-INV");
    }

    private String column(long customerId, String col) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + col + " FROM customers"
                     + " WHERE customer_id = ?")) {
            ps.setLong(1, customerId);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next(), "customer " + customerId + " missing");
                return rs.getString(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- standard recommendations: happy CRUD ----------------------------

    @Test
    void stdRecCrudHappyPathCreateListUpdateDelete() throws Exception {
        String title = token("FXSRNW");
        mvc.perform(get("/workorders/standard-recommendations"))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/workorder/"
                        + "standard-recommendations"))
                .andExpect(content().string(
                        containsString("Standard Recommendations")));
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", title)
                        .param("detail", title + " first detail"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        "/workorders/standard-recommendations"));
        long id;
        try (Connection c = ds.getConnection();
             var s = c.createStatement();
             var rs = s.executeQuery(
                     "SELECT recommendation_id FROM standard_recommendations"
                     + " WHERE rec_title = '" + title + "'")) {
            assertTrue(rs.next(), "created recommendation missing");
            id = rs.getLong(1);
        }
        recIds.add(id);
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", title))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString(title + " first detail")));
        mvc.perform(post("/workorders/standard-recommendations/" + id)
                        .param("title", title)
                        .param("detail", title + " second detail"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        "/workorders/standard-recommendations"));
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", title))
                .andExpect(content().string(
                        containsString(title + " second detail")))
                .andExpect(content().string(not(containsString(
                        title + " first detail"))));
        mvc.perform(post("/workorders/standard-recommendations/" + id
                        + "/delete"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        "/workorders/standard-recommendations"));
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", title))
                .andExpect(content().string(containsString(
                        "No standard recommendations yet.")));
    }

    // ---- standard recommendations: edge classes --------------------------

    @Test
    void stdRecF4WidthCapsKeepThe400Contract() throws Exception {
        // over-width: 400 Validation, never a raw truncation 500
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", "t".repeat(51))
                        .param("detail", "d"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("too long")));
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", "t")
                        .param("detail", "d".repeat(256)))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("too long")));
        // missing/blank required fields: labelled 400
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", "  ")
                        .param("detail", "d"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("recommendation title required")));
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", "t"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("recommendation detail required")));
    }

    @Test
    void stdRecF4ExactlyAtWidthIsAcceptedAndNeverTruncated()
            throws Exception {
        // varchar(50)/varchar(255) count CHARACTERS (utf8mb4: 4 bytes
        // per char is the row-budget limit, not the column width) —
        // exactly-at-width multi-byte text must store intact (the
        // QA-3 contract), and one character over must 400.
        String title = "字".repeat(25) + "T".repeat(25); // 50 chars
        String detail = "D".repeat(255);
        assertEquals(50, title.length());
        long id = createTracked(title, detail);
        assertEquals(title, column2("rec_title", id));
        assertEquals(detail, column2("rec_detail", id));
        // one character over the width (51 chars) must 400
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", "字".repeat(25) + "T".repeat(26))
                        .param("detail", "d"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
    }

    @Test
    void stdRecF7UnknownIdsKeepThe404ContractAndGarbageIdThe400()
            throws Exception {
        mvc.perform(post("/workorders/standard-recommendations/999999999")
                        .param("title", "t")
                        .param("detail", "d"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
        mvc.perform(post("/workorders/standard-recommendations/999999999"
                        + "/delete"))
                .andExpect(status().isNotFound())
                .andExpect(model().attribute("kind", "NotFound"));
        // F8-family typed binding: garbage path id is a client error
        mvc.perform(post("/workorders/standard-recommendations/abc")
                        .param("title", "t")
                        .param("detail", "d"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("'id'")));
    }

    @Test
    void stdRecSearchEscapesWildcardsWithoutCrashing() throws Exception {
        // q is bound as an escaped LIKE needle: '%'/ '_' stay literal
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", "%"))
                .andExpect(status().isOk());
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", "_"))
                .andExpect(status().isOk());
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", "FXSRZZZNOMATCH"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "No standard recommendations yet.")));
    }

    // ---- OC customer forms: happy wiring ---------------------------------

    @Test
    void ocAddFormRendersTheLegacyTypeSourceDropdowns() throws Exception {
        mvc.perform(get("/workorders/oc/customers/new"))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/workorder/"
                        + "oc-customer"))
                .andExpect(content().string(
                        containsString("Add OC Customer")))
                // legacy tblCustomerTypes rows
                .andExpect(content().string(
                        containsString("Charge Account")))
                .andExpect(content().string(containsString("Commercial")))
                .andExpect(content().string(
                        containsString("Wholesale")))
                // legacy tblSourceofCustomer rows
                .andExpect(content().string(
                        containsString("Newspaper Flyer")))
                .andExpect(content().string(containsString("Walk-In")))
                .andExpect(content().string(containsString("(none)")))
                .andExpect(content().string(containsString(
                        "name=\"customerType\"")))
                .andExpect(content().string(containsString(
                        "name=\"customerSource\"")));
    }

    @Test
    void ocCreateReturnsToTheCounterTabAndPersistsTypeAndSource()
            throws Exception {
        String company = token("FXOCNW");
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", company)
                        .param("customerType", "Wholesale")
                        .param("customerSource", "Referral"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workorders/tickets?tab=counter"));
        long id = -1;
        try (Connection c = ds.getConnection();
             var s = c.createStatement();
             var rs = s.executeQuery(
                     "SELECT customer_id FROM customers"
                     + " WHERE company_name = '" + company + "'")) {
            assertTrue(rs.next(), "created OC customer missing");
            id = rs.getLong(1);
        }
        custIds.add(id);
        assertEquals("Wholesale", column(id, "customer_type"));
        assertEquals("Referral", column(id, "customer_source"));
    }

    @Test
    void ocCustomerFeedsTheCounterTabAndEditsThroughTheOcForm()
            throws Exception {
        String company = token("FXOCCT");
        String woNumber = token("FXOC");
        long cid = plantOc(company, "Charge Account", "Catalog");
        plantCounterWo(cid, woNumber);
        // the counter tab lists the unpaid OC work order
        mvc.perform(get("/workorders/tickets").param("tab", "counter"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(woNumber)))
                .andExpect(content().string(containsString(company)));
        // the OC edit dialog prefills from the customer row
        String html = mvc.perform(get("/workorders/oc/customers/" + cid))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/workorder/"
                        + "oc-customer"))
                .andExpect(content().string(
                        containsString("Edit OC Customer")))
                .andExpect(content().string(
                        containsString("selected=\"selected\">Charge Account")))
                .andExpect(content().string(
                        containsString("selected=\"selected\">Catalog")))
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("/workorders/oc/customers/" + cid),
                "the edit form must post back to the OC edit route");
        // the OC update persists and returns to the counter context
        mvc.perform(post("/workorders/oc/customers/" + cid)
                        .param("customerKind", "business")
                        .param("companyName", company)
                        .param("customerType", "Retail")
                        .param("customerSource", "Walk-In"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workorders/tickets?tab=counter"));
        assertEquals("Retail", column(cid, "customer_type"));
        assertEquals("Walk-In", column(cid, "customer_source"));
    }

    @Test
    void legacyTabLinksRedirectToTheTicketWindow() throws Exception {
        // old ?tab= links on /workorders redirect to /workorders/tickets
        mvc.perform(get("/workorders").param("tab", "counter"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workorders/tickets?tab=counter"));
        mvc.perform(get("/workorders").param("tab", "estimates"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        "/workorders/tickets?tab=estimates"));
        // the ticket window's estimates tab hands off to /estimates
        mvc.perform(get("/workorders/tickets").param("tab", "estimates"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/estimates"));
        // default tab renders the workorders window
        mvc.perform(get("/workorders/tickets"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("tab", "workorders"));
    }

    @Test
    void moduleSplashRenders() throws Exception {
        mvc.perform(get("/workorders/splash"))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/workorder/splash"))
                .andExpect(content().string(
                        containsString("Work Orders / Estimates")));
    }

    // ---- OC customer forms: edge classes ---------------------------------

    @Test
    void ocFormF4WidthCapsKeepThe400Contract() throws Exception {
        // every schema width on the OC form: 400 labelled, never 500
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", "C".repeat(201)))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("company name too long")));
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "person")
                        .param("firstName", "F".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("first name too long")));
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", "C")
                        .param("taxExemptionReference", "R".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("tax exemption reference too long")));
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", "C")
                        .param("customerType", "T".repeat(41)))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("customer type too long")));
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", "C")
                        .param("customerSource", "S".repeat(65)))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("customer source too long")));
    }

    @Test
    void ocFormNotesOverTextWidthKeepThe400Contract()
            throws Exception {
        // customers.notes is TEXT (65535 BYTES); CustomerService now
        // caps the TEXT pair by UTF-8 byte count on both write paths
        // (fx-fix-oc-notes-width, FX-WO-AUX HANDOFF #1). The probe
        // posted here pinned the observed defect shape (MySQL 1406 ->
        // Invariant 500); flipped to the 400 contract. CJK payload:
        // 21845 chars = 65535 bytes, +1 ASCII = 65536 bytes — a
        // character-count cap would leak through.
        String huge = "\u6f22".repeat(21845) + "X";
        assertEquals(65536,
                huge.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        .length);
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", token("FXOCNT"))
                        .param("notes", huge))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString(
                                "notes too long (max 65535 bytes)")));
    }

    @Test
    void ocFormF7UnknownIdsKeepThe404ContractAndGarbageIdThe400()
            throws Exception {
        mvc.perform(get("/workorders/oc/customers/999999999"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
        mvc.perform(post("/workorders/oc/customers/999999999")
                        .param("customerKind", "business")
                        .param("companyName", "C"))
                .andExpect(status().isNotFound())
                .andExpect(model().attribute("kind", "NotFound"));
        // F8-family typed binding: garbage path id is a client error
        mvc.perform(get("/workorders/oc/customers/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("'id'")));
        mvc.perform(post("/workorders/oc/customers/abc")
                        .param("customerKind", "business")
                        .param("companyName", "C"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
    }

    @Test
    void ocFormF9GarbageDatesAndNumbersKeepThe400Contract()
            throws Exception {
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", "C")
                        .param("customerSince", "not-a-date"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("customerSince")));
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", "C")
                        .param("creditLimit", "12ab"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("credit limit must be numeric")));
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "corporation")
                        .param("companyName", "C"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("customer kind")));
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("company name")));
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "person"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("first or last name")));
    }

    @Test
    void ocTypeSourceOutsideTheDropdownListsAreAcceptedByDesign()
            throws Exception {
        // SUSPECTED (informational, no fix): customer_type/customer_source
        // are bare VARCHARs with no FK to a reference table (the legacy
        // tblCustomerTypes/tblSourceofCustomer rows are UI dropdowns
        // only), so an out-of-list value persists — same shape as the
        // QA-3 vehicle-engine orphan-make finding.
        String company = token("FXOCBG");
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", company)
                        .param("customerType", "Bogus Type")
                        .param("customerSource", "Bogus Source"))
                .andExpect(status().is3xxRedirection());
        long id = -1;
        try (Connection c = ds.getConnection();
             var s = c.createStatement();
             var rs = s.executeQuery(
                     "SELECT customer_id FROM customers"
                     + " WHERE company_name = '" + company + "'")) {
            assertTrue(rs.next(), "created OC customer missing");
            id = rs.getLong(1);
        }
        custIds.add(id);
        assertEquals("Bogus Type", column(id, "customer_type"));
        assertEquals("Bogus Source", column(id, "customer_source"));
    }

    // ---- tickets tabs: F8 typed binding on tab/page/size/q/filter -------

    @Test
    void ticketsGarbageTabAndTypedParamsKeepThe400Contract()
            throws Exception {
        // unknown tab: labelled Validation, never a 500
        mvc.perform(get("/workorders/tickets").param("tab", "bogus"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("Unknown ticket tab")));
        mvc.perform(get("/workorders").param("tab", "bogus"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("Unknown ticket tab")));
        // typed page/size slots: garbage is a client error (F8)
        mvc.perform(get("/workorders/tickets").param("page", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("'page'")));
        mvc.perform(get("/workorders/tickets").param("size", "1.5"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("'size'")));
        // out-of-range numerics clamp (QA-OPS contract), never error
        mvc.perform(get("/workorders/tickets")
                        .param("page", "0")
                        .param("size", "-4"))
                .andExpect(status().isOk());
        mvc.perform(get("/workorders/tickets")
                        .param("page", "99999")
                        .param("size", "100000"))
                .andExpect(status().isOk());
    }

    @Test
    void ticketsColumnFilterGarbageKeepsThe400Contract() throws Exception {
        // date-range column filters: garbage and inverted ranges 400
        mvc.perform(get("/workorders/tickets").param("tab", "counter")
                        .param("f_completedMin", "yesterday"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("Date Completed")));
        mvc.perform(get("/workorders/tickets").param("tab", "counter")
                        .param("f_completedMin", "2026-06-02")
                        .param("f_completedMax", "2026-06-01"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("start exceeds end")));
        mvc.perform(get("/workorders/tickets")
                        .param("f_receivedMin", "nope"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("Received")));
        // hostile q and sort keys stay inside the contract
        mvc.perform(get("/workorders/tickets")
                        .param("q", "' OR 1=1--")
                        .param("sort", "bogus"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        containsString("Invalid list sort")));
        mvc.perform(get("/workorders/tickets")
                        .param("q", "<script>alert(1)</script>")
                        .param("sort", "number:asc"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(
                        "<script>alert(1)</script>"))));
    }

    // ---- helpers for the exactly-at-width probe --------------------------

    private long createTracked(String title, String detail)
            throws Exception {
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", title)
                        .param("detail", detail))
                .andExpect(status().is3xxRedirection());
        long id;
        try (Connection c = ds.getConnection();
             var s = c.createStatement();
             var rs = s.executeQuery(
                     "SELECT recommendation_id FROM standard_recommendations"
                     + " WHERE rec_title = '" + title.replace("'", "''")
                     + "'")) {
            assertTrue(rs.next(), "created recommendation missing");
            id = rs.getLong(1);
        }
        recIds.add(id);
        return id;
    }

    private String column2(String col, long id) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + col + " FROM standard_recommendations"
                     + " WHERE recommendation_id = ?")) {
            ps.setLong(1, id);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next(), "recommendation " + id + " missing");
                return rs.getString(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
