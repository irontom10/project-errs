package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** QA item 3 regression: the export-limit surface on the report view.
 *  Over the limit the Print/CSV/PDF buttons must be disabled (they
 *  would otherwise submit and drop the user on a raw 400 JSON page)
 *  and the note must render; under the limit those buttons stay
 *  enabled and no note renders. The limit itself comes from
 *  ReportService.MAX_EXPORT_ROWS — never a second hardcoded copy. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ExportLimitUxTest {

    @Autowired MockMvc mvc;

    private String view(String reportId) throws Exception {
        return mvc.perform(get("/reports/view/" + reportId))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
    }

    /** The rendered opening tag of the button whose visible text is
     *  {@code label} (the pagination Next button also uses disabled,
     *  so per-button inspection is the only precise check). */
    private static String buttonTag(String html, String label) {
        int end = html.indexOf(">" + label + "</button>");
        assertTrue(end > 0, label + " button renders");
        int start = html.lastIndexOf("<button", end);
        return html.substring(start, end);
    }

    @Test
    void overLimitDisablesPrintAndExportsWithANote() throws Exception {
        // ar-statements carries the imported history population
        // (far above the 10,000-row document limit).
        String html = view("ar-statements");
        assertTrue(html.contains("errs-report-note"),
                "over-limit note renders");
        assertTrue(html.contains("-row document limit"),
                "note explains the document limit");
        String limit = new java.text.DecimalFormat("#,##0")
                .format(ReportService.MAX_EXPORT_ROWS);
        assertTrue(html.contains(">" + limit + "</span>-row document limit"),
                "note cites the service constant (" + limit + "), "
                + "not a second hardcoded copy");
        for (String label : new String[] {"Print preview",
                "PDF export", "CSV export"}) {
            assertTrue(buttonTag(html, label).contains("disabled"),
                    label + " button is disabled over the limit");
        }
    }

    @Test
    void underLimitKeepsButtonsEnabledWithoutANote() throws Exception {
        // gl-sources-of-funds: a handful of equity rows.
        String html = view("gl-sources-of-funds");
        assertFalse(html.contains("errs-report-note"),
                "no note under the limit");
        for (String label : new String[] {"Print preview",
                "PDF export", "CSV export"}) {
            assertFalse(buttonTag(html, label).contains("disabled"),
                    label + " button stays enabled under the limit");
        }
    }
}