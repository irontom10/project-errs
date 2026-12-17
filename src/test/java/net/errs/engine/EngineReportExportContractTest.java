package net.errs.engine;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.internal.reports.ReportApiController;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportPdfService;
import net.errs.internal.reports.ReportService;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/** Pure export contracts; no Spring context or database. */
class EngineReportExportContractTest {
    private static final class Family implements ReportFamily {
        private final int count;
        private final int cap;
        private ReportService.ReportParams last;
        Family(int count, int cap) { this.count = count; this.cap = cap; }
        public String reportId() { return "fixture"; }
        public String reportName() { return "Fixture"; }
        public String category() { return "Test"; }
        public List<ReportService.Column> columns() {
            return List.of(ReportService.Column.text("id", "ID"),
                    ReportService.Column.text("name", "Name"));
        }
        public ReportService.ReportResult execute(ReportService.ReportParams p) {
            last = p;
            List<Map<String, Object>> rows = new ArrayList<>();
            for (int i = 0; i < Math.min(count, Math.min(cap, p.size())); i++) {
                rows.add(Map.of("name", "Record (" + i + ")", "id", i));
            }
            return new ReportService.ReportResult(rows, Map.of(),
                    count, p.page(), p.size(), Map.of());
        }
    }

    @Test
    void exportsMoreThanTheInteractiveLimit() {
        Family f = new Family(1501, 10000);
        ReportApiController api = new ReportApiController(null,
                new ReportPdfService(), null, List.of(f));
        String csv = api.csv("fixture", null, null,
                Map.of("size", "25", "q", "example"));
        assertTrue(csv.startsWith("id,name\r\n0,Record (0)\r\n"));
        assertTrue(csv.endsWith("1500,Record (1500)\r\n"));
        assertEquals(10000, f.last.size());
        assertEquals(Map.of("q", "example"), f.last.filters());
        assertEquals(100, ReportService.interactiveSize(10000));
    }

    @Test
    void rejectsTruncatedExportsAndExcessiveCounts() {
        for (Family f : List.of(new Family(10001, 10000),
                new Family(2000, 500))) {
            ReportApiController api = new ReportApiController(null,
                    new ReportPdfService(), null, List.of(f));
            assertThrows(ErrsException.Validation.class,
                    () -> api.csv("fixture", null, null, Map.of()));
        }
    }

    @Test
    void emptyCsvStillHasStableColumns() {
        Family f = new Family(0, 10000);
        assertEquals("id,name\r\n", new ReportApiController(null,
                new ReportPdfService(), null, List.of(f))
                .csv("fixture", null, null, Map.of()));
    }

    @Test
    void pdfKeepsLiteralParenthesesAndNumbersPages() throws Exception {
        Family f = new Family(120, 10000);
        ReportApiController api = new ReportApiController(null,
                new ReportPdfService(), null, List.of(f));
        byte[] data = api.pdf("fixture", null, null, "1", Map.of()).getBody();
        assertNotNull(data);
        try (var doc = Loader.loadPDF(data)) {
            assertTrue(doc.getNumberOfPages() > 1);
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("Record (0)"));
            assertTrue(text.contains("Record (119)"));
            assertTrue(text.contains("Page 1 of " + doc.getNumberOfPages()));
        }
    }
}
