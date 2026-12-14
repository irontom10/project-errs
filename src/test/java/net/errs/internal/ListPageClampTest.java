package net.errs.internal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import net.errs.internal.ap.ApModuleService;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.vendor.VendorService;
import net.errs.internal.vehicle.VehicleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** The 0-based API lists compute OFFSET = page * size; a negative
 *  page produced a negative OFFSET and a 500 (the page controllers
 *  clamped, the services did not). Negative pages clamp to the first
 *  page. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ListPageClampTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    VendorService vendors;
    @Autowired
    CustomerService customers;
    @Autowired
    VehicleService vehicles;
    @Autowired
    ApModuleService ap;

    @Test
    void apiListsWithNegativePageClampToTheFirstPage() throws Exception {
        for (String url : new String[] {"/api/v1/vendors",
                "/api/v1/customers", "/api/v1/vehicles",
                "/api/v1/ap/bills", "/api/v1/ap/payments"}) {
            mvc.perform(get(url).param("page", "-1"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void serviceListsWithNegativePageClampToTheFirstPage() {
        assertDoesNotThrow(() -> vendors.list("", -1, 25));
        assertDoesNotThrow(() -> customers.list("", "id", -1, 25));
        assertDoesNotThrow(() -> vehicles.search("", -1, 25));
        assertDoesNotThrow(() -> vehicles.byCustomer(1, -1, 25));
        assertDoesNotThrow(() -> ap.bills("", "open", -1, 25));
        assertDoesNotThrow(() -> ap.payments("", -1, 25));
        assertDoesNotThrow(() -> ap.sublets("", -1, 25));
    }
}
