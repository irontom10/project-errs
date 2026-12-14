package net.errs.internal.vendor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/** The active flag comes from form/JSON string values: the page
 *  checkbox posts "on" (or nothing), JSON clients post "true"/"false".
 *  Regression: any non-null value counted as true, so {"active":
 *  "false"} activated the vendor. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class VendorActiveFlagTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    VendorService vendors;

    private String code(String suffix) {
        return "VACT-" + suffix;
    }

    private long newVendor(String suffix) {
        return vendors.create(Map.of(
                "vendorCode", code(suffix),
                "name", "VENDOR ACT " + suffix,
                "active", "true"));
    }

    @Test
    void updateParsesActiveFlagStrings() {
        String suffix = String.valueOf(System.nanoTime());
        long id = newVendor(suffix);
        assertTrue(vendors.get(id).active());

        vendors.update(id, Map.of(
                "vendorCode", code(suffix),
                "name", "VENDOR ACT EDIT",
                "active", "false"));
        assertFalse(vendors.get(id).active());

        vendors.update(id, Map.of(
                "vendorCode", code(suffix),
                "name", "VENDOR ACT EDIT2",
                "active", "on"));
        assertTrue(vendors.get(id).active());

        vendors.update(id, Map.of(
                "vendorCode", code(suffix),
                "name", "VENDOR ACT EDIT3"));
        assertFalse(vendors.get(id).active());
    }

    @Test
    void apiPutJsonActiveFalseDeactivates() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        long id = newVendor(suffix);
        mvc.perform(put("/api/v1/vendors/" + id)
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorCode", code(suffix),
                        "name", "VENDOR ACT PUT",
                        "active", "false"))))
                .andExpect(status().isOk());
        assertFalse(vendors.get(id).active());
    }
}
