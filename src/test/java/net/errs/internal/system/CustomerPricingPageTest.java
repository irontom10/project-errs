package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** QA lane fx-probe-customer-pricing: the customer pricing cluster
 *  (customer_pricing / customer_contract_prices / pricing_matrix_tiers)
 *  page battery on the dev profile — the committed twin of the 139-check
 *  live HTTP battery (report FX-CUSTOMER-PRICING.md). Fixtures are
 *  SQL-seeded per test and hard-deleted in @AfterEach (the shared dev DB
 *  persists); every write path is checked for its edge contract
 *  (400/404/302), its SQL effect and its value-attr round-trip. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CustomerPricingPageTest {

    @Autowired
    MockMvc mvc;

    private long cust;
    private String partNumber;

    @BeforeEach
    void fixtures() throws Exception {
        String tag = Long.toString(System.nanoTime(), 36);
        cust = insertKey("INSERT INTO customers (customer_kind, company_name)"
                + " VALUES ('business', ?)", "FXPAGE CUST " + tag);
        partNumber = "FXPAGEP" + tag;
        insertKey("INSERT INTO parts (part_number, description, stock_item)"
                + " VALUES (?, 'page probe part', TRUE)", partNumber);
        cleanShop363Pricing();
    }

    @AfterEach
    void cleanup() throws Exception {
        cleanShop363Pricing();
        sql("DELETE FROM customers WHERE customer_id = ?", cust);
        sql("DELETE FROM parts WHERE part_number = ?", partNumber);
    }

    /** Shop 363 started this lane with zero pricing rows; delete the
     *  fixture-shaped residue so each test starts from a clean slate. */
    private void cleanShop363Pricing() throws Exception {
        sql("DELETE FROM customer_pricing WHERE shop_id = 363"
                + " AND customer_id = " + cust);
        sql("DELETE FROM customer_contract_prices WHERE shop_id = 363"
                + " AND customer_id = " + cust);
        sql("DELETE FROM pricing_matrix_tiers WHERE shop_id = 363"
                + " AND ((scope_kind = 'customer' AND subject_id = " + cust + ")"
                + " OR scope_kind = 'level')");
        sql("DELETE FROM pricing_levels WHERE shop_id = 363 AND level_code = 'A'");
    }

    private long insertKey(String sql, String arg) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(sql,
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, arg);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private void sql(String stmt, Object... args) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(stmt)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
        }
    }

    private String scalar(String query) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(query);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                Object v = rs.getObject(i);
                sb.append(i > 1 ? "\t" : "").append(v == null ? "NULL" : v.toString());
            }
            return sb.toString();
        }
    }

    private int count(String query) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(query);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private String pageOf(String path) throws Exception {
        return mvc.perform(get(path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }

    /** The rendered <input ...> tag for a field name (QA-2 extraction). */
    private static String tag(String page, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "<input[^>]*name=\"" + java.util.regex.Pattern.quote(name) + "\"[^>]*>")
                .matcher(page);
        return m.find() ? m.group(0) : "";
    }

    private String customerUrl() {
        return "/customers/" + cust + "/pricing";
    }

    // ---- customer page: baseline + gates ---------------------------------

    @Test
    void customerPageBaselineAndGates() throws Exception {
        String page = pageOf(customerUrl());
        assertTrue(page.contains("Customer Pricing"));
        assertTrue(page.contains("No contract prices."));
        // Default profile: A/A selected, no negotiated rate, empty matrix.
        assertTrue(page.contains("name=\"laborLevel\""), "labor level select");
        assertTrue(page.contains("value=\"A\" selected=\"selected\""));
        // Unset negotiated rate renders an empty value attr (QA-2 rule:
        // read the input tag, not stripped text).
        String rateTag = tag(page, "negotiatedRate");
        assertTrue(rateTag.contains("name=\"negotiatedRate\""));
        assertTrue(rateTag.contains("value=\"\""), "unset rate renders empty: " + rateTag);
        // Gates: soft-deleted / missing / non-numeric customer ids.
        mvc.perform(get("/customers/999999999/pricing"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/customers/abc/pricing"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/customers/-5/pricing"))
                .andExpect(status().isNotFound());
        sql("UPDATE customers SET deleted_at = NOW() WHERE customer_id = ?", cust);
        mvc.perform(get(customerUrl())).andExpect(status().isNotFound());
    }

    // ---- customer profile write path --------------------------------------

    @Test
    void profileWriteRoundTripAndEdges() throws Exception {
        MvcResult saved = mvc.perform(post(customerUrl())
                .param("laborLevel", "B").param("partsLevel", "C")
                .param("negotiatedRate", "150"))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertTrue(saved.getResponse().getHeader("Location")
                .endsWith(customerUrl() + "?saved"));
        assertEquals("B\tC\t150.0000", scalar("SELECT labor_level, parts_level,"
                + " negotiated_rate FROM customer_pricing"
                + " WHERE shop_id = 363 AND customer_id = " + cust));
        assertEquals(1, count("SELECT COUNT(*) FROM customer_pricing"
                + " WHERE shop_id = 363 AND customer_id = " + cust));
        // Value attrs render the stored row (QA-2 extraction rule).
        String page = pageOf(customerUrl());
        assertTrue(page.contains("value=\"B\" selected=\"selected\""));
        assertTrue(page.contains("value=\"C\" selected=\"selected\""));
        assertTrue(page.contains("value=\"150.0000\""));
        // Edge classes: enum, parse, sign, scale; exactly-at-scale accepted.
        mvc.perform(post(customerUrl()).param("laborLevel", "Z")
                .param("partsLevel", "C"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl()).param("laborLevel", "B")
                .param("partsLevel", "C").param("negotiatedRate", "abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl()).param("laborLevel", "B")
                .param("partsLevel", "C").param("negotiatedRate", "-5"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl()).param("laborLevel", "B")
                .param("partsLevel", "C").param("negotiatedRate", "0.123456"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl()).param("laborLevel", "B")
                .param("partsLevel", "C").param("negotiatedRate", "12.3450"))
                .andExpect(status().is3xxRedirection());
        assertEquals("12.3450", scalar("SELECT negotiated_rate FROM customer_pricing"
                + " WHERE shop_id = 363 AND customer_id = " + cust));
        // Blank rate clears the override (documented form semantics).
        mvc.perform(post(customerUrl()).param("laborLevel", "B")
                .param("partsLevel", "C").param("negotiatedRate", ""))
                .andExpect(status().is3xxRedirection());
        assertEquals("NULL", scalar("SELECT negotiated_rate FROM customer_pricing"
                + " WHERE shop_id = 363 AND customer_id = " + cust));
        // Missing customer: 404 at the subject gate before any write.
        mvc.perform(post("/customers/999999999/pricing")
                .param("laborLevel", "A").param("partsLevel", "A"))
                .andExpect(status().isNotFound());
    }

    // ---- customer matrix write path ----------------------------------------

    @Test
    void matrixWriteRoundTripAndEdges() throws Exception {
        // The page renders the matrix of the profile's partsLevel — set it
        // to C first (the live battery's sequence; default is A).
        mvc.perform(post(customerUrl()).param("laborLevel", "A")
                .param("partsLevel", "C").param("negotiatedRate", ""))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post(customerUrl() + "/matrix")
                .param("level", "C").param("matrix", "0,50\n100,25"))
                .andExpect(status().is3xxRedirection());
        assertEquals(2, count("SELECT COUNT(*) FROM pricing_matrix_tiers"
                + " WHERE shop_id = 363 AND scope_kind = 'customer'"
                + " AND subject_id = " + cust));
        String page = pageOf(customerUrl());
        assertTrue(page.contains("0, 50"), "tier text round-trips");
        assertTrue(page.contains("100, 25"));
        // Matrix edge classes.
        mvc.perform(post(customerUrl() + "/matrix").param("level", "C")
                .param("matrix", "5,10"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl() + "/matrix").param("level", "C")
                .param("matrix", "0,-5"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl() + "/matrix").param("level", "C")
                .param("matrix", "0,50\n0,60"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl() + "/matrix").param("level", "C")
                .param("matrix", "0,10001"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl() + "/matrix").param("level", "C")
                .param("matrix", "0, 50, extra"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl() + "/matrix").param("level", "Z")
                .param("matrix", "0,50"))
                .andExpect(status().isBadRequest());
        // Blank removes the contribution.
        mvc.perform(post(customerUrl() + "/matrix").param("level", "C")
                .param("matrix", ""))
                .andExpect(status().is3xxRedirection());
        assertEquals(0, count("SELECT COUNT(*) FROM pricing_matrix_tiers"
                + " WHERE shop_id = 363"));
    }

    // ---- contract price write path ------------------------------------------

    @Test
    void contractWriteRoundTripAndEdges() throws Exception {
        mvc.perform(post(customerUrl() + "/contract")
                .param("partNumber", partNumber).param("unitPrice", "12.34"))
                .andExpect(status().is3xxRedirection());
        assertEquals("12.3400", scalar("SELECT unit_price FROM customer_contract_prices"
                + " WHERE shop_id = 363 AND customer_id = " + cust));
        String page = pageOf(customerUrl());
        assertTrue(page.contains(">" + partNumber + "</td>"));
        assertTrue(page.contains(">12.3400</td>"));
        // Duplicate submission upserts (idempotent, one row).
        mvc.perform(post(customerUrl() + "/contract")
                .param("partNumber", partNumber).param("unitPrice", "20"))
                .andExpect(status().is3xxRedirection());
        assertEquals(1, count("SELECT COUNT(*) FROM customer_contract_prices"
                + " WHERE shop_id = 363 AND customer_id = " + cust));
        assertEquals("20.0000", scalar("SELECT unit_price FROM customer_contract_prices"
                + " WHERE shop_id = 363 AND customer_id = " + cust));
        assertFalse(pageOf(customerUrl()).contains(">12.3400</td>"));
        // Edge classes: unknown part, garbage and negative price, missing param.
        mvc.perform(post(customerUrl() + "/contract")
                .param("partNumber", "FXPAGEP-NONE").param("unitPrice", "5"))
                .andExpect(status().isNotFound());
        mvc.perform(post(customerUrl() + "/contract")
                .param("partNumber", partNumber).param("unitPrice", "abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl() + "/contract")
                .param("partNumber", partNumber).param("unitPrice", "-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(customerUrl() + "/contract")
                .param("unitPrice", "5"))
                .andExpect(status().isBadRequest());
        // Blank price removes the contract (documented form semantics).
        mvc.perform(post(customerUrl() + "/contract")
                .param("partNumber", partNumber).param("unitPrice", ""))
                .andExpect(status().is3xxRedirection());
        assertEquals(0, count("SELECT COUNT(*) FROM customer_contract_prices"
                + " WHERE shop_id = 363 AND customer_id = " + cust));
        assertTrue(pageOf(customerUrl()).contains("No contract prices."));
    }

    // ---- system level + matrix guards ----------------------------------------

    @Test
    void levelAndSystemMatrixGuards() throws Exception {
        mvc.perform(post("/system/pricing/level")
                .param("level", "A").param("mode", "fixed")
                .param("laborRate", "150"))
                .andExpect(status().is3xxRedirection());
        assertEquals("fixed\t150.0000", scalar("SELECT pricing_mode, labor_rate"
                + " FROM pricing_levels WHERE shop_id = 363 AND level_code = 'A'"));
        assertTrue(pageOf("/system/pricing?level=A").contains("value=\"150.0000\""));
        mvc.perform(post("/system/pricing/level")
                .param("level", "A").param("mode", "bogus"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/system/pricing/level")
                .param("level", "Z").param("mode", "fixed"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/system/pricing/level")
                .param("level", "A").param("mode", "fixed")
                .param("laborRate", "abc"))
                .andExpect(status().isBadRequest());
        // 14 integer digits exceeds the bounded() 12-digit integer cap.
        mvc.perform(post("/system/pricing/level")
                .param("level", "A").param("mode", "fixed")
                .param("laborRate", "99999999999999"))
                .andExpect(status().isBadRequest());
        // Level matrix save + the markup-mode guards.
        mvc.perform(post("/system/pricing/matrix")
                .param("level", "A").param("scope", "level").param("subject", "0")
                .param("matrix", "0,40"))
                .andExpect(status().is3xxRedirection());
        assertEquals(1, count("SELECT COUNT(*) FROM pricing_matrix_tiers"
                + " WHERE shop_id = 363 AND scope_kind = 'level'"));
        assertTrue(pageOf("/system/pricing?level=A").contains("0, 40"));
        mvc.perform(post("/system/pricing/level")
                .param("level", "A").param("mode", "markup"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/system/pricing/matrix")
                .param("level", "A").param("scope", "level").param("subject", "0")
                .param("matrix", ""))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/system/pricing/level")
                .param("level", "A").param("mode", "fixed"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/system/pricing/matrix")
                .param("level", "A").param("scope", "level").param("subject", "0")
                .param("matrix", ""))
                .andExpect(status().is3xxRedirection());
        assertEquals(0, count("SELECT COUNT(*) FROM pricing_matrix_tiers"
                + " WHERE shop_id = 363"));
        // Subject gates on the system matrix route.
        mvc.perform(post("/system/pricing/matrix")
                .param("level", "A").param("scope", "vendor")
                .param("subject", "999999999").param("matrix", "0,40"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/system/pricing/matrix")
                .param("level", "A").param("scope", "category")
                .param("subject", "0").param("matrix", "0,40"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/system/pricing/matrix")
                .param("level", "A").param("scope", "customer")
                .param("subject", "999999999").param("matrix", "0,40"))
                .andExpect(status().isNotFound());
    }

    // ---- settings page scope guards ------------------------------------------

    @Test
    void settingsPageScopeGuards() throws Exception {
        mvc.perform(get("/system/pricing?level=Z"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing?scope=bogus&subject=1"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing?scope=vendor&subject=999999999"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/system/pricing?scope=customer&subject=0"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/system/pricing?subject=abc"))
                .andExpect(status().isBadRequest());
        // Calculator input edge (QA-8/F15 contract) + value echo.
        mvc.perform(get("/system/pricing?cost=abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing?cost=-5"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing?cost=10"))
                .andExpect(status().isOk());
        assertTrue(pageOf("/system/pricing?cost=10").contains("value=\"10\""));
    }

    // ---- quote resolution ladder ----------------------------------------------

    @Test
    void quoteResolutionLadder() throws Exception {
        // Level A fixed 150; profile A/A without a negotiated rate.
        mvc.perform(post("/system/pricing/level")
                .param("level", "A").param("mode", "fixed")
                .param("laborRate", "150"))
                .andExpect(status().is3xxRedirection());
        String labor = mvc.perform(get("/system/pricing/quote?customerId=" + cust
                + "&kind=labor")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(labor.contains("level default"));
        assertTrue(labor.contains("150.0000"));
        // Negotiated rate overrides the level rate.
        mvc.perform(post(customerUrl()).param("laborLevel", "A")
                .param("partsLevel", "A").param("negotiatedRate", "99"))
                .andExpect(status().is3xxRedirection());
        labor = mvc.perform(get("/system/pricing/quote?customerId=" + cust
                + "&kind=labor")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(labor.contains("customer negotiated"));
        assertTrue(labor.contains("99.0000"));
        // Contract price overrides the part stack.
        mvc.perform(post(customerUrl() + "/contract")
                .param("partNumber", partNumber).param("unitPrice", "12.34"))
                .andExpect(status().is3xxRedirection());
        String partQuote = mvc.perform(get("/system/pricing/quote?customerId=" + cust
                + "&kind=part&partNumber=" + partNumber + "&cost=10"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(partQuote.contains("contract price"));
        assertTrue(partQuote.contains("12.3400"));
        // No contract + fixed level + no fixed price for the part -> 400.
        mvc.perform(post(customerUrl() + "/contract")
                .param("partNumber", partNumber).param("unitPrice", ""))
                .andExpect(status().is3xxRedirection());
        MvcResult fallback = mvc.perform(get("/system/pricing/quote?customerId="
                + cust + "&kind=part&partNumber=" + partNumber + "&cost=10"))
                .andExpect(status().isBadRequest()).andReturn();
        assertTrue(body(fallback).contains("No positive fixed price"));
        // Quote guards.
        mvc.perform(get("/system/pricing/quote"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing/quote?customerId=" + cust
                + "&kind=bogus"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing/quote?customerName=zzznomatch"
                + "&kind=part"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing/quote?customerId=999999999"
                + "&kind=part&partNumber=" + partNumber + "&cost=10"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/system/pricing/quote?customerId=" + cust
                + "&kind=part&partNumber=FXPAGEP-NONE&cost=10"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/system/pricing/quote?customerId=" + cust
                + "&kind=part&partNumber=" + partNumber + "&cost=abc"))
                .andExpect(status().isBadRequest());
    }
}
