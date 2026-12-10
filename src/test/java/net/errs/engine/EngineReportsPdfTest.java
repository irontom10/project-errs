package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.internal.reports.ReportPdfService;
import net.errs.internal.reports.ReportService;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Report PDF + CSV export infrastructure: unit-level render test
 * (synthetic result, no DB) plus endpoint tests against a real family
 * (gl-trial-balance) on the disposable DB.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineReportsPdfTest {

    @Autowired
    MockMvc mvc;

    @Test
    void rendersSyntheticResultToValidPdf() throws Exception {
        ReportPdfService pdf = new ReportPdfService();
        List<ReportService.Column> columns = List.of(
                ReportService.Column.text("accountCode", "Account"),
                ReportService.Column.text("accountName", "Name"),
                ReportService.Column.money("balance", "Balance"));

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("accountCode", "1000");
        row.put("accountName", "Checking (Test (Co))");
        row.put("balance", new BigDecimal("1234.56"));
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("balance", new BigDecimal("1234.56"));

        ReportService.ReportResult result = new ReportService.ReportResult(
                List.of(row), totals, 1, 0, 100, Map.of());

        byte[] bytes = pdf.render("Test Report", "From: 2026-01-01",
                result, columns);

        // PDF magic bytes
        assertEquals('%', bytes[0]);
        assertEquals('P', bytes[1]);
        assertEquals('D', bytes[2]);
        assertEquals('F', bytes[3]);

        // Valid PDF loadable by PDFBox, with extractable text
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            assertTrue(doc.getNumberOfPages() >= 1);
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("Test Report"), "title present");
            assertTrue(text.contains("1234.56"), "money value present");
            assertTrue(text.contains("Checking"), "name present");
        }
    }

    @Test
    void pdfEndpointReturnsPdfForRealFamily() throws Exception {
        MvcResult res = mvc.perform(
                        get("/api/v1/reports/gl-trial-balance/pdf"))
                .andExpect(status().isOk())
                .andReturn();
        byte[] bytes = res.getResponse().getContentAsByteArray();
        assertTrue(bytes.length > 500, "pdf body non-trivial");
        assertEquals('%', bytes[0]);
        assertEquals("PDF", new String(bytes, 1, 3));
        assertTrue(res.getResponse().getContentType().startsWith(
                "application/pdf"), "content type");
    }

    @Test
    void csvEndpointEmitsHeaderRowWithCommas() throws Exception {
        MvcResult res = mvc.perform(
                        get("/api/v1/reports/gl-trial-balance/csv"))
                .andExpect(status().isOk())
                .andReturn();
        String csv = res.getResponse().getContentAsString();
        String[] lines = csv.split("\n");
        assertTrue(lines.length >= 1, "csv non-empty");
        assertTrue(lines[0].contains(","),
                "header row has commas: " + lines[0]);
        assertTrue(res.getResponse().getContentType().startsWith(
                "text/csv"), "content type");
    }
}