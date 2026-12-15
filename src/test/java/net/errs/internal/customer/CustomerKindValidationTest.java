package net.errs.internal.customer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** Per-kind identifier rule: a business customer requires a company
 *  name, an individual requires a first or last name — the
 *  server-side half of the conditional form fields (QA: "a business
 *  doesn't have a first name; an individual customer can't have a
 *  business name"). */
@SpringBootTest
@ActiveProfiles("dev")
class CustomerKindValidationTest {

    @Autowired
    CustomerService customers;

    private Map<String, String> form(String kind) {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", kind);
        return f;
    }

    @Test
    void businessRequiresACompanyName() {
        Map<String, String> f = form("business");
        f.put("firstName", "Contact");
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class, () -> customers.create(f));
        assertTrue(e.getMessage().contains("company name"),
                "the refusal names the missing identifier: "
                        + e.getMessage());
    }

    @Test
    void personRequiresAPersonName() {
        Map<String, String> f = form("person");
        f.put("companyName", "Sole Prop LLC");
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class, () -> customers.create(f));
        assertTrue(e.getMessage().contains("first or last name"),
                "the refusal names the missing identifier: "
                        + e.getMessage());
    }

    @Test
    void eachKindAcceptsItsOwnIdentifier() {
        Map<String, String> b = form("business");
        b.put("companyName", "Kind Test Business " + System.nanoTime());
        assertDoesNotThrow(() -> customers.create(b));
        Map<String, String> p = form("person");
        p.put("lastName", "KindTest" + System.nanoTime() % 100000000L);
        assertDoesNotThrow(() -> customers.create(p));
    }
}