package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * kb/16 selector-path parity: the Reports/Marketing menu's Repair
 * Order, Profit Producer and Vehicle paths must offer the criteria
 * their families actually consume (ReportCriteria), and submitted
 * criteria must run against the real DB without validation errors.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class SelectorCriteriaPathsTest {

    @Autowired
    MockMvc mvc;

    @Test
    void repairOrderSelectorOffersWriterCustomerStatus() throws Exception {
        String html = mvc.perform(get("/reports/view/ro-totals"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("name=\"writerId\""),
                "ro-totals offers the writer filter");
        assertTrue(html.contains("name=\"customerId\""),
                "ro-totals offers the customer filter");
        assertTrue(html.contains("name=\"status\""),
                "ro-totals offers the WO status filter");
        assertTrue(html.contains(">In progress<"),
                "status select carries the real WO statuses");
    }

    @Test
    void profitSelectorOffersScopeAndSegment() throws Exception {
        String detail = mvc.perform(get("/reports/view/profit-detail"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(detail.contains("name=\"scope\""),
                "profit-detail offers the scope filter");
        assertTrue(detail.contains("name=\"customer\""),
                "profit-detail offers the customer filter");

        String cust = mvc.perform(get("/reports/view/profit-cust-list"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(cust.contains("name=\"segment\""),
                "profit-cust-list offers the segment filter");
        assertTrue(cust.contains(">Commercial<"),
                "segment select carries the legacy segments");
    }

    @Test
    void customerSourceAndTypeOfferSearch() throws Exception {
        // kb/16 Customer Source Of / Customer Type Of criteria: the
        // families search q (customer id or name), so the view must
        // offer that filter.
        for (String id : java.util.List.of("cust-source", "cust-type")) {
            String html = mvc.perform(get("/reports/view/" + id))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(html.contains("name=\"q\""),
                    id + " offers the customer search filter");
        }
    }

    @Test
    void vehicleSelectorOffersRealFiltersAndRunsThem() throws Exception {
        String targeting = mvc.perform(
                get("/reports/view/vehicle-targeting"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(targeting.contains("name=\"make\""),
                "vehicle-targeting offers the make filter");
        assertTrue(targeting.contains("name=\"zipFrom\""),
                "vehicle-targeting offers the ZIP range");

        // criteria actually submitted run without validation errors
        mvc.perform(get("/reports/view/vehicle-service-due")
                .param("q", "ups")
                .param("mileageFrom", "100")
                .param("mileageTo", "500000"))
                .andExpect(status().isOk());
        mvc.perform(get("/reports/view/ro-totals")
                .param("status", "completed")
                .param("writerId", "1"))
                .andExpect(status().isOk());
    }
}
