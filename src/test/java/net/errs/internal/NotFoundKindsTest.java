package net.errs.internal;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.accounting.AccountingService;
import net.errs.internal.ap.ApModuleService;
import net.errs.internal.canned.CannedJobsService;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.estimate.EstimateViewService;
import net.errs.internal.parts.PartGroupService;
import net.errs.internal.parts.PartService;
import net.errs.internal.purchasing.PurchasingService;
import net.errs.internal.reminders.ReminderService;
import net.errs.internal.vehicle.VehicleCatalogService;
import net.errs.internal.zipcode.ZipCodeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Missing entities raise NotFound (404), not Validation (400): the
 *  kind contract of GlobalExceptionHandler. Modules historically threw
 *  Validation for "not found" lookups; sibling modules (work orders,
 *  vendors, vehicles) already used NotFound. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class NotFoundKindsTest {

    private static final long MISSING = 999999999L;

    @Autowired
    MockMvc mvc;
    @Autowired
    CustomerService customers;
    @Autowired
    PartService parts;
    @Autowired
    ApModuleService ap;
    @Autowired
    CannedJobsService canned;
    @Autowired
    EstimateViewService estimates;
    @Autowired
    AccountingService accounting;
    @Autowired
    PurchasingService purchasing;
    @Autowired
    ZipCodeService zips;
    @Autowired
    VehicleCatalogService catalogs;
    @Autowired
    PartGroupService groups;
    @Autowired
    ReminderService reminders;
    @Autowired
    net.errs.internal.vendor.VendorService vendors;

    @Test
    void apiMissingEntitiesReturn404WithNotFoundKind() throws Exception {
        mvc.perform(get("/api/v1/customers/" + MISSING))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NotFound"));
        mvc.perform(get("/api/v1/parts/" + MISSING))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NotFound"));
        mvc.perform(get("/api/v1/ap/bills/" + MISSING))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NotFound"));
    }

    @Test
    void pageMissingEntitiesRenderThe404ErrorWindow() throws Exception {
        mvc.perform(get("/customers/" + MISSING))
                .andExpect(status().isNotFound());
    }

    @Test
    void serviceLookupsThrowNotFound() throws Exception {
        assertThrows(ErrsException.NotFound.class,
                () -> customers.get(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> parts.get(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> ap.bill(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> canned.detail(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> estimates.detail(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> accounting.glEntry(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> purchasing.get(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> zips.delete(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> catalogs.deleteMake(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> groups.delete("999999999"));
        assertThrows(ErrsException.NotFound.class,
                () -> reminders.markSent(MISSING));
        // Vendor sub-views 404 on a stale id (were Validation 400).
        assertThrows(ErrsException.NotFound.class,
                () -> vendors.bills(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> vendors.payments(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> vendors.balance(MISSING));
        mvc.perform(get("/api/v1/vendors/" + MISSING + "/bills"))
                .andExpect(status().isNotFound());
    }

    @Test
    void apPayloadVendorRefsAreInputNotResources() {
        // A dangling vendor id in a bill/payment payload is invalid
        // input (400 Validation), unlike the vendor sub-view GETs
        // above (404 NotFound).
        assertThrows(ErrsException.Validation.class,
                () -> ap.createBill(MISSING, "INV-X", null, null, null,
                        List.of()));
        assertThrows(ErrsException.Validation.class,
                () -> ap.pay(new ApModuleService.PaymentInput(MISSING,
                        BigDecimal.ONE, "CHECK",
                        LocalDateTime.now(), "REF-X", List.of())));
    }
}
