package net.errs.internal.vendor;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.util.HashMap;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** FX-sweep-parts F4: VendorService.create/update bound every form
 *  field raw into the vendors columns (widths identical in errs_db_2
 *  and portable-v1.sql: vendor_code 100, name 200, contact_name 200,
 *  phone 40, email 254, address lines 200, city/region 100, postal
 *  20, country char(2)). Over-width input was MariaDB 1406 / H2
 *  conversion -> Invariant 500; the edge now caps with the house
 *  message and exactly-at-width stays accepted (QA-3 contract). */
@SpringBootTest
@ActiveProfiles("dev")
class VendorWidthTest {

    @Autowired
    VendorService vendors;
    @Autowired
    javax.sql.DataSource dataSource;

    private static String s(int n, char c) {
        return String.valueOf(c).repeat(n);
    }

    private static Map<String, String> base(String code) {
        Map<String, String> f = new HashMap<>();
        f.put("vendorCode", code);
        f.put("name", "VENDOR FX WIDTH");
        f.put("active", "true");
        return f;
    }

    @Test
    void overwidthFieldsRejectedAtTheEdge() {
        String run = String.valueOf(System.nanoTime());
        try {
            String[][] over = {
                {"vendorCode", s(101, 'V'), "vendor code too long (max 100 characters)"},
                {"name", s(201, 'N'), "vendor name too long (max 200 characters)"},
                {"contactName", s(201, 'C'), "contact name too long (max 200 characters)"},
                {"phone", s(41, '1'), "phone too long (max 40 characters)"},
                {"email", s(255, 'e'), "email too long (max 254 characters)"},
                {"addressLine1", s(201, 'L'), "address line 1 too long (max 200 characters)"},
                {"addressLine2", s(201, 'L'), "address line 2 too long (max 200 characters)"},
                {"city", s(101, 'Y'), "city too long (max 100 characters)"},
                {"region", s(101, 'R'), "region too long (max 100 characters)"},
                {"postalCode", s(21, '1'), "postal code too long (max 20 characters)"},
                {"countryCode", "USA", "country code too long (max 2 characters)"},
            };
            for (String[] o : over) {
                Map<String, String> f = base("FXV-" + run);
                f.put(o[0], o[1]);
                assertEquals(o[2],
                        assertThrows(ErrsException.Validation.class,
                                () -> vendors.create(f)).getMessage(),
                        "field " + o[0]);
            }
            // Update path: same edge.
            long id = vendors.create(base("FXV-" + run));
            Map<String, String> f = base("FXV-" + run);
            f.put("name", s(201, 'N'));
            assertEquals("vendor name too long (max 200 characters)",
                    assertThrows(ErrsException.Validation.class,
                            () -> vendors.update(id, f)).getMessage());
        } finally {
            clean(run);
        }
    }

    @Test
    void exactlyAtWidthAccepted() {
        String run = String.valueOf(System.nanoTime());
        String code = ("FXV-" + run + s(100, 'x'));
        code = code.substring(0, 100);
        Map<String, String> f = new HashMap<>();
        f.put("vendorCode", code);
        f.put("name", s(200, 'N'));
        f.put("contactName", s(200, 'C'));
        f.put("phone", s(40, '1'));
        f.put("email", s(242, 'e') + "@example.com");
        f.put("addressLine1", s(200, 'L'));
        f.put("addressLine2", s(200, 'L'));
        f.put("city", s(100, 'Y'));
        f.put("region", s(100, 'R'));
        f.put("postalCode", s(20, '1'));
        f.put("countryCode", "US");
        f.put("notes", s(1000, 'n'));
        f.put("active", "true");
        try {
            long id = assertDoesNotThrow(() -> vendors.create(f));
            assertEquals(200, vendors.get(id).name().length());
            f.put("name", s(200, 'M'));
            assertDoesNotThrow(() -> vendors.update(id, f));
        } finally {
            clean(run);
        }
    }

    private void clean(String run) {
        try (Connection c = dataSource.getConnection();
             var ps = c.prepareStatement(
                     "DELETE FROM vendors WHERE vendor_code LIKE ?")) {
            ps.setString(1, "FXV-" + run + "%");
            ps.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
