package net.errs.internal.workorder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

/** Shop scoping of the legacy Check Mileage prompt (bug-hunt-r2).
 *  work_orders is shop-owned, so the previous-odometer regression
 *  prompt must compare only the serving shop's readings. The foreign
 *  shop whose higher reading must NOT fire the prompt is planted by
 *  the test itself (TestEnv.newEnv — random shop id, TEST-prefixed
 *  tokens, FK-safe close()), never read from ambient data (fx-fix-
 *  scoping-tests): the class passes on any DB state, including
 *  single-shop. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class MileagePromptShopScopingTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    ShopContext shopContext;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();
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

    private long asset() throws Exception {
        long id = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", "R2S-" + System.nanoTime());
        assetIds.add(id);
        return id;
    }

    private long businessCustomer(String tag) {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "0R2-" + tag + "-" + System.nanoTime()));
        custIds.add(id);
        return id;
    }

    /** Datetimes are passed as literals (no TZ translation on the
     *  datasource URL) so date-range comparisons are exact. */
    private long wo(long shopId, long custId, long assetId,
            String createdAt, long odometerOut) throws Exception {
        return insert("INSERT INTO work_orders (work_order_number,"
                + " shop_id, customer_id, asset_id, status,"
                + " odometer_out, created_at)"
                + " VALUES (?, ?, ?, ?, 'closed', ?, ?)",
                "R2S-" + shopId + "-" + System.nanoTime(), shopId,
                custId, assetId, odometerOut, createdAt);
    }

    @Test
    void mileagePromptComparesServingShopReadingsOnly()
            throws Exception {
        long other = plantForeignShop().handles().shopId();
        long cust = businessCustomer("CM");
        long asset = asset();
        wo(shop(), cust, asset, "2026-07-15 10:00:00", 100);
        wo(other, cust, asset, "2026-06-15 10:00:00", 50000);

        // 1000 is below the OTHER shop's 50000 reading but above this
        // shop's 100: the legacy Check Mileage prompt must not fire
        // and the work order must be created directly.
        mvc.perform(post("/workorders")
                .param("customerId", String.valueOf(cust))
                .param("assetId", String.valueOf(asset))
                .param("odometerIn", "1000"))
                .andExpect(status().is3xxRedirection());
    }
}
