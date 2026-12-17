package net.errs.internal.system;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Page-level coverage for the frmQBExport / frmQBUnckeck /
 * frmPeachExport surfaces (MockMvc against the wired controller and
 * the production service bean). The service-level proof — balanced
 * IIF, marks, undo, guards, shop isolation — is InterchangeExportTest.
 * Fixtures are tagged per-test and removed in cleanup.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class QuickBooksExportPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> entryIds = new ArrayList<>();
    private final List<String> prefKeys = new ArrayList<>();
    private final List<String> fileNames = new ArrayList<>();
    private long auditFloor;
    private int seq = 0;

    @org.junit.jupiter.api.BeforeEach
    void captureAuditFloor() throws Exception {
        auditFloor = queryLong("SELECT COALESCE(MAX(event_id), 0)"
                + " FROM errs_audit_events");
    }

    @AfterEach
    void cleanUp() throws Exception {
        exec("DELETE FROM errs_audit_events WHERE event_id > ?",
                auditFloor);
        for (String name : fileNames) {
            java.nio.file.Files.deleteIfExists(
                    java.nio.file.Path.of("exports", name));
        }
        for (Long id : entryIds) {
            exec("DELETE FROM journal_lines WHERE journal_entry_id = ?", id);
            exec("DELETE FROM journal_entries WHERE journal_entry_id = ?", id);
        }
        for (Long id : woIds) {
            exec("DELETE FROM export_marks WHERE work_order_id = ?", id);
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
        }
        for (Long id : custIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", id);
        }
        for (String key : prefKeys) {
            exec("DELETE FROM shop_preferences WHERE shop_id = ?"
                    + " AND pref_key = ?", shop.shopId(), key);
        }
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
        }
    }

    private long queryLong(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** One fixture WO with a posted, balanced workorder_close journal
     *  (AR Dr / LABOR Cr 100.00) so the page flow exports rather than
     *  skips; the service-level proof lives in InterchangeExportTest.
     *  Tagged T8P* / R8 fixtures, removed in cleanup (shared DB). */
    private void plantWo() throws Exception {
        if (custIds.isEmpty()) {
            exec("INSERT INTO customers (customer_kind, company_name,"
                    + " created_at, updated_at) VALUES ('business',"
                    + " 'R8 Page Fixtures', NOW(6), NOW(6))");
            custIds.add(queryLong("SELECT MAX(customer_id) FROM customers"));
        }
        String woNumber = "T8P" + (++seq);
        exec("INSERT INTO work_orders (work_order_number, shop_id,"
                + " customer_id, status, completed_at, created_at,"
                + " updated_at) VALUES (?, ?, ?, 'invoiced',"
                + " '2003-07-04 10:00:00', NOW(6), NOW(6))",
                woNumber, shop.shopId(), custIds.getFirst());
        long woId = queryLong("SELECT MAX(work_order_id) FROM work_orders"
                + " WHERE work_order_number = ?", woNumber);
        woIds.add(woId);
        // A posted, balanced workorder_close journal so the page flow
        // exports rather than skips (service-level proof lives in
        // InterchangeExportTest).
        exec("INSERT INTO journal_entries (shop_id, entry_number,"
                + " entry_date, source_kind, source_reference, status,"
                + " posted_at) VALUES (?, ?, '2003-07-04',"
                + " 'workorder_close', ?, 'posted', NOW(6))",
                shop.shopId(), "JE-" + woNumber, woNumber);
        long entryId = queryLong("SELECT MAX(journal_entry_id) FROM"
                + " journal_entries WHERE source_reference = ?", woNumber);
        long ar = queryLong("SELECT ledger_account_id FROM"
                + " ledger_accounts WHERE shop_id = ? AND account_code = '1040'",
                shop.shopId());
        long labor = queryLong("SELECT ledger_account_id FROM"
                + " ledger_accounts WHERE shop_id = ? AND account_code = '3020'",
                shop.shopId());
        exec("INSERT INTO journal_lines (journal_entry_id, line_number,"
                + " ledger_account_id, debit, credit) VALUES (?, 1, ?, 100.00, 0)",
                entryId, ar);
        exec("INSERT INTO journal_lines (journal_entry_id, line_number,"
                + " ledger_account_id, debit, credit) VALUES (?, 2, ?, 0, 100.00)",
                entryId, labor);
        entryIds.add(entryId);
    }

    private void plantQbPrefs() throws Exception {
        for (String key : List.of("qbAccountsReceivable", "qbChecking",
                "qbLaborIncome", "qbInventoryIncome", "qbSubletIncome",
                "qbShopIncome", "qbTaxesPaid", "qbOtherIncome")) {
            exec("DELETE FROM shop_preferences WHERE shop_id = ?"
                    + " AND pref_key = ?", shop.shopId(), key);
            exec("INSERT INTO shop_preferences (shop_id, pref_key,"
                    + " pref_value) VALUES (?, ?, ?)", shop.shopId(), key,
                    "R8-QB-" + key);
            prefKeys.add(key);
        }
    }

    @Test
    void exportPagesRenderLegacyControls() throws Exception {
        mvc.perform(get("/system/qb-export"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Please Enter Date Range")))
                .andExpect(content().string(
                        containsString("Include Previously Sent"
                                + " Work Orders?")))
                .andExpect(content().string(
                        containsString("Include UnPaid AR Work Orders?")))
                .andExpect(content().string(containsString("Create File")));
        mvc.perform(get("/system/peach-export"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("PAWData.mdb")));
        mvc.perform(get("/system/qb-uncheck"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Please Enter Date Range")));
    }

    @Test
    void uncheckPostRedirectsWithCount() throws Exception {
        mvc.perform(post("/system/qb-uncheck")
                        .param("begin", "1999-01-01")
                        .param("end", "1999-12-31"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/system/qb-uncheck?unchecked=0"));
    }

    @Test
    void exportPostRedirectsWithOutcome() throws Exception {
        plantQbPrefs();
        plantWo();
        mvc.perform(post("/system/qb-export")
                        .param("begin", "2003-07-04")
                        .param("end", "2003-07-04")
                        .param("chkUnAr", "on"))
                .andExpect(status().is3xxRedirection())
                .andExpect(result -> {
                    String url = result.getResponse().getRedirectedUrl();
                    assertTrue(url.contains("exported=")
                            && url.contains("skipped=")
                            && url.contains("file=QBExport-"), url);
                    int i = url.indexOf("file=");
                    fileNames.add(url.substring(i + 5,
                            Math.min(url.length(),
                                    url.indexOf('&', i) < 0
                                            ? url.length()
                                            : url.indexOf('&', i))));
                });
        // The download surface validates names (no traversal, 404s).
        mvc.perform(get("/system/qb-export/file").param("name", "nope.iif"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/system/qb-export/file")
                        .param("name", "../secrets.txt"))
                .andExpect(status().isBadRequest());
    }
}
