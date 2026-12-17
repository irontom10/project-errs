package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * kb/16 print parity for the Complete Customer List (rep_cust_completelist):
 * the print route must carry the legacy document structure — title
 * "Complete Customer List" with the Total count on the same band, the
 * legacy column set (Company / Name / Sponsor / Address /
 * City,State,Zip Code / Home / Office / Since), and the dated footer.
 * The JSON/CSV contract keeps the same row keys so the API consumers
 * and the print page stay in sync.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CustomerListPrintParityTest {

    @Autowired
    MockMvc mvc;

    @Test
    void printRouteCarriesLegacyTitleColumnsAndFooter() throws Exception {
        // q=1 -> customer_id 1: bounded rows so the 10k export cap
        // never depends on ambient customer-table growth.
        String html = mvc.perform(get("/reports/print/customer-list")
                .param("q", "1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // legacy title band + Total (kb/16: "Complete Customer List",
        // "Total: 596")
        assertTrue(html.contains("Complete Customer List"),
                "print title must be the legacy report title");
        assertTrue(html.contains("Total:"),
                "print document must carry the legacy Total count");
        // legacy column set
        for (String header : new String[] {
                ">Company<", ">Name<", ">Sponsor<", ">Address<",
                "City,State,Zip Code", ">Home<", ">Office<", ">Since<"}) {
            assertTrue(html.contains(header),
                    "legacy print column missing: " + header);
        }
        // dated footer (legacy "Friday, December 11, 2026")
        assertTrue(html.contains("report-footer"),
                "print document must carry the dated footer");
    }

    @Test
    void jsonCarriesTheLegacyRowKeys() throws Exception {
        String json = mvc.perform(get("/api/v1/reports/customer-list")
                .param("size", "5"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        for (String key : new String[] {
                "companyName", "name", "sponsor", "address",
                "cityStateZip", "home", "office", "since"}) {
            assertTrue(json.contains("\"" + key + "\""),
                    "row key missing from JSON contract: " + key);
        }
    }
}