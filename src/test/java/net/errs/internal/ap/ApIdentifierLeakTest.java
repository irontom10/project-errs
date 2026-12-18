package net.errs.internal.ap;

import java.util.ArrayList;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import net.errs.internal.vendor.VendorService;
import net.errs.internal.ap.ApModuleService.AllocationInput;
import net.errs.internal.ap.ApModuleService.BillLineInput;
import net.errs.internal.ap.ApModuleService.PaymentInput;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Identifier rule (docs/shared-list-grid.md): database primary keys
 *  are routing values only. Regression coverage for the AP surfaces
 *  that used to leak them: the bill detail heading and its allocation
 *  grid showed the vendor_bill / vendor_payment primary keys and the
 *  pay form listed the bill primary key as a column. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ApIdentifierLeakTest {

    @Autowired
    javax.sql.DataSource ds;

    private final List<Long> planted = new ArrayList<>();

    @Autowired
    MockMvc mvc;
    @Autowired
    ApModuleService ap;
    @Autowired
    VendorService vendors;

    private long newVendor() {
        String suffix = String.valueOf(System.nanoTime());
        long id = vendors.create(Map.of(
                "vendorCode", "LEAKV-" + suffix,
                "name", "LEAK VENDOR " + suffix,
                "active", "true"));
        planted.add(id);
        return id;
    }

    private long newBill(long vendor, String invoiceNumber) {
        return ap.createBill(vendor, invoiceNumber, LocalDate.now(),
                LocalDate.now().plusDays(30), null,
                List.of(new BillLineInput(null, "leak line",
                        BigDecimal.ONE, new BigDecimal("10.00"))))
                .vendorBillId();
    }

    @Test
    void billDetailHeadingUsesTheInvoiceNumber() throws Exception {
        long vendor = newVendor();
        String invoice = "LEAKINV-" + System.nanoTime();
        long bill = newBill(vendor, invoice);
        String html = mvc.perform(get("/ap/bills/" + bill))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("Vendor Bill " + invoice),
                "the heading carries the business identifier");
        assertFalse(html.contains("Vendor Bill " + bill),
                "the primary key must not be a heading identifier");
    }

    @Test
    void billDetailHeadingWithoutInvoiceNumberStaysGeneric()
            throws Exception {
        long vendor = newVendor();
        long bill = newBill(vendor, null);
        String html = mvc.perform(get("/ap/bills/" + bill))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("Vendor Bill"), "generic heading");
        assertFalse(html.contains("Vendor Bill " + bill),
                "the primary key must not be a heading identifier");
    }

    @Test
    void allocationGridShowsReferenceNotPaymentKey() throws Exception {
        long vendor = newVendor();
        long bill = newBill(vendor,
                "LEAKINV-" + System.nanoTime());
        String ref = "LEAKPAY-" + System.nanoTime();
        ap.pay(new PaymentInput(vendor, new BigDecimal("10.00"),
                "CHECK", LocalDateTime.now(), ref,
                List.of(new AllocationInput(bill,
                        new BigDecimal("10.00")))));
        String html = mvc.perform(get("/ap/bills/" + bill))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains(ref), "the payment reference renders");
        assertFalse(html.contains("<th>Payment ID</th>"),
                "the payment primary key column must not render");
    }

    @Test
    void payFormListsInvoiceNumbersNotBillKeys() throws Exception {
        long vendor = newVendor();
        long bill = newBill(vendor,
                "LEAKINV-" + System.nanoTime());
        String html = mvc.perform(get("/ap/payments/new")
                .param("vendorId", String.valueOf(vendor)))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertFalse(html.contains("<th>Bill ID</th>"),
                "the primary key column must not render");
        assertTrue(html.contains("<th>Invoice #</th>"),
                "the invoice number column renders");
        assertTrue(html.contains("name=\"amount_" + bill + "\""),
                "the bill id stays a routing value in the form");
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.deleteVendorFixtures(ds, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}