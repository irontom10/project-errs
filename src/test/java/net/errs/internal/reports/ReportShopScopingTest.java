package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.TestEnv;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Shop scoping of the customer-family reports (bug-hunt-r2).
 *  customers is a global table, but work_orders is shop-owned:
 *  woCount/totalSpent (com-family, customer-detail) and lastService
 *  (cust-targeting) must reflect only the serving shop's work orders.
 *  The foreign shop the fixtures plant work orders for is planted by
 *  the test itself (TestEnv.newEnv — random shop id, TEST-prefixed
 *  tokens, FK-safe close()), never read from ambient data (fx-fix-
 *  scoping-tests): the class passes on any DB state, including
 *  single-shop. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ReportShopScopingTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    ShopContext shopContext;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();
    private final java.util.Map<Long, String> custNames =
            new java.util.HashMap<>();
    private final List<TestEnv.Env> foreignEnvs = new ArrayList<>();

    private long shop() {
        return shopContext.shopId();
    }

    /** A foreign shop planted for this test; closed by cleanUp. */
    private TestEnv.Env plantForeignShop() {
        TestEnv.Env env = TestEnv.newEnv();
        foreignEnvs.add(env);
        return env;
    }

    @AfterEach
    void cleanUp() throws Exception {
        // Foreign-shop closure (planted shop + its unused env
        // fixtures) first; the customer closures then remove the
        // fixtures' work orders for EVERY shop plus the customer rows.
        TestEnv.closeAll(foreignEnvs.toArray(new TestEnv.Env[0]));
        foreignEnvs.clear();
        for (long c : custIds) {
            TestEnv.deleteCustomerFixtures(ds, c);
        }
        for (long a : assetIds) {
            exec("DELETE FROM assets WHERE asset_id = ?", a);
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

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    /** Business customer whose name sorts ahead of lettered names
     *  (only NULL-company customers sort before it), so report scans
     *  find it on the first pages. */
    private long businessCustomer(String tag) {
        String name = "0R2-" + tag + "-" + System.nanoTime();
        long id = customers.create(Map.of(
                "customerKind", "business", "companyName", name));
        custIds.add(id);
        custNames.put(id, name);
        return id;
    }

    private long asset() throws Exception {
        long id = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", "R2S-" + System.nanoTime());
        assetIds.add(id);
        return id;
    }

    /** Datetimes are passed as literals (no TZ translation on the
     *  datasource URL) so HAVING date-range comparisons are exact. */
    private long wo(long shopId, long custId, long assetId,
            String createdAt, long odometerOut) throws Exception {
        return insert("INSERT INTO work_orders (work_order_number,"
                + " shop_id, customer_id, asset_id, status,"
                + " odometer_out, created_at)"
                + " VALUES (?, ?, ?, ?, 'closed', ?, ?)",
                "R2S-" + shopId + "-" + System.nanoTime(), shopId,
                custId, assetId, odometerOut, createdAt);
    }

    /** Scan report pages for one customer's row; null when absent.
     *  Pages cap at 6 x 1000 rows — far beyond the dev population.
     *  Rows carry the business name, not the raw id (ID-leak fix), so
     *  the scan matches the fixture's unique company name. */
    private JsonNode findRow(String reportId, long customerId,
            String... extra) throws Exception {
        String name = custNames.get(customerId);
        assertNotNull(name, "fixture company name recorded");
        for (int page = 0; page < 6; page++) {
            MockHttpServletRequestBuilder req =
                    get("/api/v1/reports/" + reportId)
                    .param("size", "1000")
                    .param("page", String.valueOf(page));
            for (int i = 0; i < extra.length; i += 2) {
                req.param(extra[i], extra[i + 1]);
            }
            String json = mvc.perform(req)
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            JsonNode rows = mapper.readTree(json).get("rows");
            for (JsonNode row : rows) {
                if (name.equals(row.get("companyName").asText())) {
                    return row;
                }
            }
            if (rows.size() < 1000) {
                return null;
            }
        }
        return null;
    }

    @Test
    void customerReportsCountOnlyServingShopWorkOrders()
            throws Exception {
        long other = plantForeignShop().handles().shopId();
        long cust = businessCustomer("CB");
        long asset = asset();
        // one work order per shop for the same global customer
        wo(shop(), cust, asset, "2026-07-15 10:00:00", 100);
        wo(other, cust, asset, "2026-06-15 10:00:00", 50000);

        var com = findRow("com-family", cust);
        assertNotNull(com, "customer missing from com-family report");
        assertEquals(1, com.get("woCount").asInt(),
                "com-family woCount must count only the serving shop");

        var detail = findRow("customer-detail", cust);
        assertNotNull(detail,
                "customer missing from customer-detail report");
        assertEquals(1, detail.get("woCount").asInt(),
                "customer-detail woCount must count only the serving"
                + " shop's work orders");
        assertEquals(0, detail.get("totalSpent").asInt(),
                "no invoices exist for the fixture customer");
    }

    @Test
    void targetingReportUsesServingShopLastServiceOnly()
            throws Exception {
        long other = plantForeignShop().handles().shopId();
        long cust = businessCustomer("CT");
        long asset = asset();
        wo(other, cust, asset, "2026-06-15 10:00:00", 0);

        // mode=within on 2026-06-15: the OTHER shop's service must
        // not qualify the customer (no serving-shop work order at all)
        assertNull(findRow("cust-targeting", cust,
                "from", "2026-06-15", "to", "2026-06-15"),
                "other shop's service must not leak into lastService");

        // positive control: a serving-shop service inside the range
        // still qualifies
        long cust2 = businessCustomer("CT2");
        wo(shop(), cust2, asset(), "2026-07-15 10:00:00", 0);
        assertNotNull(findRow("cust-targeting", cust2,
                "from", "2026-07-15", "to", "2026-07-15"),
                "serving-shop service inside range must qualify");
    }
}
