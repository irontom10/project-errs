package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import javax.sql.DataSource;

/**
 * kb/16 invoice/estimate/mechanic-worksheet parity: the print route for
 * wo-invoice / wo-estimate / mech-worksheet renders a SINGLE-RECORD
 * legacy document (header band with shop identity, customer/vehicle
 * info, parts+labor grids, totals column, signature line) driven by a
 * record selector — not a list table. Without a record selection the
 * route offers the selector over the family's own rows. The JSON/CSV
 * family contract (list rows) is untouched. Fixture-tagged and
 * self-cleaning.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WoDocumentPrintParityTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;

    @Test
    void invoicePrintsAsSingleRecordDocumentWithSelector()
            throws Exception {
        String suffix = "DOCINV" + System.nanoTime();
        long customerId = 0;
        long woId = 0;
        long invoiceId = 0;
        try (Connection c = ds.getConnection()) {
            customerId = insertCustomer(c, suffix);
            woId = insertWorkOrder(c, suffix, customerId);
            invoiceId = insertInvoice(c, suffix, woId, customerId);
            insertInvoiceLines(c, invoiceId);

            // selector mode: no record chosen yet. The family only
            // narrows by customerId/date, so scope the candidate list
            // the same way a legacy datasheet filter would.
            String selector = mvc.perform(
                    get("/reports/print/wo-invoice")
                            .param("customerId",
                                    String.valueOf(customerId)))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(selector.contains("name=\"invoice\""),
                    "selector must offer the invoice record input");
            assertTrue(selector.contains(suffix),
                    "selector must list the fixture invoice");

            // document mode: the selected invoice renders as a document
            String doc = mvc.perform(get("/reports/print/wo-invoice")
                    .param("invoice", "WINV-" + suffix))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(doc.contains("INVOICE"), "document title");
            assertTrue(doc.contains("WINV-" + suffix),
                    "document number");
            assertTrue(doc.contains("Emergency Road &amp; Repair Service"),
                    "shop identity header");
            assertTrue(doc.contains(">Parts<"), "parts grid band");
            assertTrue(doc.contains(">Labor<"), "labor grid band");
            assertTrue(doc.contains("Invoice total"),
                    "totals column");
            assertTrue(doc.contains("doc-sign"),
                    "legacy signature line");
            assertTrue(doc.contains("report-footer"),
                    "dated footer");
            assertTrue(!doc.contains(">Invoice Date<"),
                    "list-table columns must not render in document mode");

            // copies apply to the document too
            String two = mvc.perform(get("/reports/print/wo-invoice")
                    .param("invoice", "WINV-" + suffix)
                    .param("copies", "2"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(two.split("class=\"paper copy", -1).length == 3,
                    "two copies = two paper blocks");
        } finally {
            cleanup(suffix, customerId, woId, invoiceId);
        }
    }

    @Test
    void estimateAndMechWorksheetPrintAsDocuments() throws Exception {
        String suffix = "DOCEST" + System.nanoTime();
        long customerId = 0;
        long woId = 0;
        long estimateId = 0;
        try (Connection c = ds.getConnection()) {
            customerId = insertCustomer(c, suffix);
            woId = insertWorkOrder(c, suffix, customerId);
            estimateId = insertEstimate(c, suffix, woId, customerId);
            insertEstimateLines(c, estimateId);
            insertWorksheetLines(c, woId);

            String est = mvc.perform(get("/reports/print/wo-estimate")
                    .param("estimate", "WEST-" + suffix))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(est.contains("ESTIMATE"), "document title");
            assertTrue(est.contains("WEST-" + suffix),
                    "document number");
            assertTrue(est.contains("Estimate total"),
                    "totals column");

            String sheet = mvc.perform(get("/reports/print/mech-worksheet")
                    .param("wo", "WD-" + suffix))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(sheet.contains("MECHANIC WORK SHEET"),
                    "document title");
            assertTrue(sheet.contains(">Parts<"), "parts grid band");
            assertTrue(sheet.contains(">Labor<"), "labor grid band");

            // without P/L the cost/profit columns drop out
            String bare = mvc.perform(get("/reports/print/mech-worksheet")
                    .param("wo", "WD-" + suffix)
                    .param("withPL", "false"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(!bare.contains("Unit cost"),
                    "With Out P/L drops the cost column");
        } finally {
            cleanup(suffix, customerId, woId, estimateId);
        }
    }

    @Test
    void jsonContractStaysListShaped() throws Exception {
        String json = mvc.perform(get("/api/v1/reports/wo-invoice")
                .param("size", "5"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(json.contains("\"invoiceNumber\""),
                "wo-invoice JSON keeps the list contract");
        assertTrue(json.contains("\"grandTotal\""),
                "wo-invoice JSON keeps the list contract");
    }

    @Test
    void documentPdfMatchesBrowserDocument() throws Exception {
        String suffix = "DOCPDF" + System.nanoTime();
        long customerId = 0;
        long woId = 0;
        long invoiceId = 0;
        try (Connection c = ds.getConnection()) {
            customerId = insertCustomer(c, suffix);
            woId = insertWorkOrder(c, suffix, customerId);
            invoiceId = insertInvoice(c, suffix, woId, customerId);
            insertInvoiceLines(c, invoiceId);

            byte[] one = mvc.perform(get("/api/v1/reports/wo-invoice/pdf")
                    .param("invoice", "WINV-" + suffix))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            String text = pdfText(one);
            assertTrue(text.contains("INVOICE"), "PDF document title");
            assertTrue(text.contains("WINV-" + suffix),
                    "PDF document number");
            assertTrue(text.contains("Emergency Road & Repair Service"),
                    "PDF shop identity header");
            assertTrue(text.contains("Invoice total"),
                    "PDF totals block");
            assertTrue(text.contains("$108.00"), "PDF total value");
            assertTrue(text.contains("Page 1 of 1"), "PDF page footer");
            assertEquals(1, pdfPages(one), "one copy = one page");

            byte[] two = mvc.perform(get("/api/v1/reports/wo-invoice/pdf")
                    .param("invoice", "WINV-" + suffix)
                    .param("copies", "2"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            assertEquals(2, pdfPages(two), "two copies = two pages");

            // no record parameter: the first candidate renders (the
            // selector's top-Print fallback), scoped to the fixture.
            byte[] auto = mvc.perform(get("/api/v1/reports/wo-invoice/pdf")
                    .param("customerId", String.valueOf(customerId)))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            assertTrue(pdfText(auto).contains("WINV-" + suffix),
                    "PDF falls back to the first candidate record");
        } finally {
            cleanup(suffix, customerId, woId, invoiceId);
        }
    }

    private static String pdfText(byte[] pdfBytes) throws Exception {
        try (org.apache.pdfbox.pdmodel.PDDocument d =
                     org.apache.pdfbox.Loader.loadPDF(pdfBytes)) {
            return new org.apache.pdfbox.text.PDFTextStripper()
                    .getText(d);
        }
    }

    private static int pdfPages(byte[] pdfBytes) throws Exception {
        try (org.apache.pdfbox.pdmodel.PDDocument d =
                     org.apache.pdfbox.Loader.loadPDF(pdfBytes)) {
            return d.getNumberOfPages();
        }
    }

    // -- fixtures ----------------------------------------------------

    private long insertCustomer(Connection c, String suffix)
            throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO customers (customer_kind, company_name,"
                + " first_name, last_name)"
                + " VALUES ('business', ?, 'Doc', 'Test')",
                PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "TEST DOC " + suffix);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long insertWorkOrder(Connection c, String suffix,
                                 long customerId) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO work_orders (shop_id, customer_id,"
                + " work_order_number, status)"
                + " VALUES (363, ?, ?, 'completed')",
                PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, customerId);
            ps.setString(2, "WD-" + suffix);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long insertInvoice(Connection c, String suffix, long woId,
                               long customerId) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO invoices (shop_id, customer_id,"
                + " work_order_id, invoice_number, status, issued_on,"
                + " subtotal, tax_amount, total_amount)"
                + " VALUES (363, ?, ?, ?, 'issued', CURRENT_DATE,"
                + " 100.00, 8.00, 108.00)",
                PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, customerId);
            ps.setLong(2, woId);
            ps.setString(3, "WINV-" + suffix);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private void insertInvoiceLines(Connection c, long invoiceId)
            throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO invoice_lines (invoice_id, line_number,"
                + " line_kind, description, quantity, unit_price,"
                + " line_subtotal, tax_amount, line_total)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setLong(1, invoiceId);
            ps.setInt(2, 1);
            ps.setString(3, "part");
            ps.setString(4, "doc part line");
            ps.setBigDecimal(5, new java.math.BigDecimal("2.0000"));
            ps.setBigDecimal(6, new java.math.BigDecimal("10.0000"));
            ps.setBigDecimal(7, new java.math.BigDecimal("20.00"));
            ps.setBigDecimal(8, new java.math.BigDecimal("1.60"));
            ps.setBigDecimal(9, new java.math.BigDecimal("21.60"));
            ps.addBatch();
            ps.setLong(1, invoiceId);
            ps.setInt(2, 2);
            ps.setString(3, "labor");
            ps.setString(4, "doc labor line");
            ps.setBigDecimal(5, new java.math.BigDecimal("1.0000"));
            ps.setBigDecimal(6, new java.math.BigDecimal("80.0000"));
            ps.setBigDecimal(7, new java.math.BigDecimal("80.00"));
            ps.setBigDecimal(8, new java.math.BigDecimal("6.40"));
            ps.setBigDecimal(9, new java.math.BigDecimal("86.40"));
            ps.addBatch();
            ps.executeBatch();
        }
    }

    private long insertEstimate(Connection c, String suffix, long woId,
                                long customerId) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO estimates (estimate_number, shop_id,"
                + " customer_id, asset_id, status)"
                + " VALUES (?, 363, ?, NULL, 'draft')",
                PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "WEST-" + suffix);
            ps.setLong(2, customerId);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private void insertEstimateLines(Connection c, long estimateId)
            throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO estimate_lines (estimate_id, line_number,"
                + " line_kind, description, quantity, unit_price,"
                + " taxable) VALUES (?, ?, ?, ?, ?, ?, 1)")) {
            ps.setLong(1, estimateId);
            ps.setInt(2, 1);
            ps.setString(3, "part");
            ps.setString(4, "est part line");
            ps.setBigDecimal(5, new java.math.BigDecimal("1.0000"));
            ps.setBigDecimal(6, new java.math.BigDecimal("50.0000"));
            ps.addBatch();
            ps.setLong(1, estimateId);
            ps.setInt(2, 3);
            ps.setString(3, "labor");
            ps.setString(4, "est labor line");
            ps.setBigDecimal(5, new java.math.BigDecimal("2.0000"));
            ps.setBigDecimal(6, new java.math.BigDecimal("25.0000"));
            ps.addBatch();
            ps.executeBatch();
        }
    }

    private void insertWorksheetLines(Connection c, long woId)
            throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO work_order_parts (work_order_id,"
                + " line_number, description, quantity, unit_price,"
                + " unit_cost, taxable) VALUES (?, 1, 'sheet part',"
                + " 1.0000, 10.0000, 6.0000, 1)")) {
            ps.setLong(1, woId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO work_order_labor (work_order_id,"
                + " line_number, description, estimated_hours,"
                + " hourly_rate, taxable) VALUES (?, 1, 'sheet labor',"
                + " 1.5000, 40.0000, 1)")) {
            ps.setLong(1, woId);
            ps.executeUpdate();
        }
    }

    private void cleanup(String suffix, long customerId, long woId,
                         long extraId) throws Exception {
        try (Connection c = ds.getConnection()) {
            net.errs.engine.EngineDb.exec(c,
                    "DELETE il FROM invoice_lines il JOIN invoices i"
                    + " ON i.invoice_id = il.invoice_id"
                    + " WHERE i.invoice_number = ?", "WINV-" + suffix);
            net.errs.engine.EngineDb.exec(c,
                    "DELETE i FROM invoices i WHERE i.invoice_number = ?",
                    "WINV-" + suffix);
            net.errs.engine.EngineDb.exec(c,
                    "DELETE el FROM estimate_lines el JOIN estimates e"
                    + " ON e.estimate_id = el.estimate_id"
                    + " WHERE e.estimate_number = ?", "WEST-" + suffix);
            net.errs.engine.EngineDb.exec(c,
                    "DELETE e FROM estimates e WHERE e.estimate_number = ?",
                    "WEST-" + suffix);
            net.errs.engine.EngineDb.exec(c,
                    "DELETE FROM work_order_parts WHERE work_order_id = ?",
                    woId);
            net.errs.engine.EngineDb.exec(c,
                    "DELETE FROM work_order_labor WHERE work_order_id = ?",
                    woId);
            net.errs.engine.EngineDb.exec(c,
                    "DELETE FROM work_orders WHERE work_order_id = ?",
                    woId);
            net.errs.engine.EngineDb.exec(c,
                    "DELETE FROM customers WHERE customer_id = ?",
                    customerId);
        }
    }
}