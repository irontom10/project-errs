package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * kb/16 print-layout metadata: the stock-sheet write-in grid and the
 * label sheet are per-family print layouts selected by controller
 * metadata (printLayout / labelCols), never by reportId comparisons
 * in the template. The plain list table stays the default.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PrintLayoutTest {

    @Autowired
    MockMvc mvc;

    @Test
    void inventoryWorksheetPrintsTheStockSheetLayout() throws Exception {
        String html = mvc.perform(
                get("/reports/print/inventory-worksheet"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("printLayout",
                        "stock-sheet"))
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("Counted by"),
                "stock sheet keeps the legacy count-by line");
        assertTrue(html.contains("Verified by"),
                "stock sheet keeps the verify-by signature");
        assertTrue(html.contains("stock-count"),
                "stock sheet renders the write-in grid");
        assertTrue(html.contains(">Actual count<"),
                "stock sheet keeps the write-in column headers");
        assertTrue(html.contains(">Notes</th>"),
                "stock sheet keeps the notes column");
    }

    @Test
    void listFamiliesKeepThePlainTableLayout() throws Exception {
        // q=1 -> customer_id 1: bounded rows so the 10k export cap
        // never depends on ambient customer-table growth.
        mvc.perform(get("/reports/print/customer-list")
                .param("q", "1"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("printLayout",
                        org.hamcrest.Matchers.nullValue()))
                .andExpect(model().attribute("labelCols",
                        org.hamcrest.Matchers.nullValue()));
        String html = mvc.perform(get("/reports/print/customer-list")
                .param("q", "1"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("doc-table"),
                "list families render the plain table");
        assertTrue(!html.contains("Counted by"),
                "no stock-sheet chrome leaks into list prints");
    }

    @Test
    void labelSheetStaysDrivenByTheParsedSelection() throws Exception {
        String html = mvc.perform(get("/reports/print/parts-barcode")
                .param("q", "PLT-NOMATCH")
                .param("pCols", "5")
                .param("pStart", "7"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("labelCols", 5))
                .andExpect(model().attribute("labelStart", 7))
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("starting at #"),
                "frmSelectLabel selection renders the label sheet");
        assertTrue(html.contains(">7</span>"),
                "the parsed start number carries through");
    }
}
