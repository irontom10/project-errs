package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** QA item 2 regression: the vehicle-history PRINT document carries
 *  the legacy rptVehicleHistory per-vehicle header — Customer
 *  Information block, then Vehicle Information block — above the
 *  work-order grid when the asset filter selects one vehicle, and no
 *  header on the multi-vehicle listing. The paper stylesheet's @page
 *  rule already prints the legacy "Page X of Y" footer. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class VehicleHistoryPrintHeaderTest {

    @Autowired MockMvc mvc;
    @Autowired DataSource ds;
    @Autowired CustomerService customers;
    @Autowired EngineHolder engines;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long a : assetIds) {
            exec("DELETE FROM asset_customer_links WHERE asset_id = ?", a);
            exec("DELETE FROM work_orders WHERE asset_id = ?", a);
            exec("DELETE FROM assets WHERE asset_id = ?", a);
        }
        for (long c : custIds) {
            exec("DELETE FROM customer_addresses WHERE customer_id = ?", c);
            exec("DELETE FROM customer_contacts WHERE customer_id = ?", c);
            exec("DELETE FROM work_orders WHERE customer_id = ?", c);
            exec("DELETE FROM customers WHERE customer_id = ?", c);
        }
        custIds.clear();
        assetIds.clear();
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

    @Test
    void printCarriesTheLegacyPerVehicleHeader() throws Exception {
        long shopId = engines.engine().config().shopId();
        String company = "RVH-" + System.nanoTime();
        long cust = customers.create(Map.of(
                "customerKind", "business", "companyName", company));
        custIds.add(cust);
        exec("INSERT INTO customer_addresses (customer_id,"
                + " address_kind, recipient, address_line1, city, region,"
                + " postal_code, country_code) VALUES (?, 'billing', ?,"
                + " '1 Print Way', 'PRINTVILLE', 'PS', '33333', 'US')",
                cust, company);
        String plate = "RVHPLATE-" + System.nanoTime();
        String unit = "RVHUNIT-" + System.nanoTime();
        long asset = insert("INSERT INTO assets (asset_kind,"
                + " manufacturer, model, model_year, license_plate,"
                + " unit_number) VALUES ('vehicle', 'RVHMK', 'RVHMDL',"
                + " 2019, ?, ?)", plate, unit);
        assetIds.add(asset);
        exec("INSERT INTO asset_customer_links (asset_id, customer_id,"
                + " relationship_kind) VALUES (?, ?, 'owner')", asset, cust);
        String woNumber = "RVH-WO-" + System.nanoTime();
        insert("INSERT INTO work_orders (work_order_number, shop_id,"
                + " customer_id, asset_id, status, created_at)"
                + " VALUES (?, ?, ?, ?, 'closed',"
                + " '2026-07-15 10:00:00')",
                woNumber, shopId, cust, asset);

        // Per-vehicle document: header blocks above the WO grid.
        String html = mvc.perform(get("/reports/print/vehicle-history")
                .param("asset", String.valueOf(asset)))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("Customer Information"),
                "legacy ReportHeader block renders");
        assertTrue(html.contains("Vehicle Information"),
                "legacy PageHeader block renders");
        assertTrue(html.contains(company), "owner company in the header");
        assertTrue(html.contains("1 Print Way"),
                "billing address in the header");
        assertTrue(html.contains("PRINTVILLE PS 33333"),
                "city/state/zip in the header");
        assertTrue(html.contains(plate), "license plate in the header");
        assertTrue(html.contains(unit), "unit number in the header");
        assertTrue(html.contains("2019 RVHMK RVHMDL"),
                "legacy Year Make Model vehicle label");
        assertTrue(html.contains(woNumber), "WO grid still renders");
        assertTrue(html.contains("doc-band"),
                "header uses the legacy paper stylesheet bands");
        assertFalse(html.contains("Customer ID"),
                "header never carries the raw customer id (QA item 1)");

        // Multi-vehicle listing (narrowed by WO number to stay inside
        // the export limit): no per-vehicle header.
        String plain = mvc.perform(get("/reports/print/vehicle-history")
                .param("q", woNumber))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertFalse(plain.contains("Customer Information"),
                "no header without the asset filter");
        assertTrue(plain.contains(woNumber),
                "the WO still renders in the listing");
    }
}
