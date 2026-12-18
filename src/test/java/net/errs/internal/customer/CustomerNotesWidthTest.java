package net.errs.internal.customer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** fx-fix-oc-notes-width: customers.notes and customers.internal_comments
 *  are the two TEXT columns of the customer domain (65535 BYTES under
 *  utf8mb4). CustomerService capped every VARCHAR width (QA-7) but never
 *  capped the TEXT pair — over-width input reached MySQL strict mode and
 *  escaped as Invariant 500 (pinned in WoAuxSurfacesProbeTest, FX-WO-AUX
 *  HANDOFF #1). TEXT counts BYTES, never characters: the probes use CJK
 *  payloads so a character-count cap would leak through (the labor-lane
 *  precedent, fx-probe-labor-writes). Both write paths (create + update)
 *  carry the cap; exactly-at-width input must still persist and
 *  round-trip. Fixtures are planted through the service and removed via
 *  TestEnv.deleteCustomerFixtures (fixture hygiene). */
@SpringBootTest
@ActiveProfiles("dev")
class CustomerNotesWidthTest {

    @Autowired
    CustomerService customers;

    @Autowired
    DataSource ds;

    /** Planted fixture ids (cleanup scope; tracked per hygiene). */
    private final List<Long> planted = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        long[] ids = new long[planted.size()];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = planted.get(i);
        }
        TestEnv.deleteCustomerFixtures(ds, ids);
        planted.clear();
    }

    /** 21845 CJK chars = 65535 UTF-8 bytes; +1 ASCII = 65536 BYTES but
     *  only 21846 CHARACTERS — a char-count cap would let this through. */
    private static String overWidthBytes() {
        String s = "\u6f22".repeat(21845) + "X";
        assertEquals(65536,
                s.getBytes(StandardCharsets.UTF_8).length,
                "the payload must be 65536 UTF-8 bytes");
        return s;
    }

    /** Exactly at the TEXT width: 21845 CJK chars = 65535 bytes. */
    private static String exactlyAtWidth() {
        String s = "\u6f22".repeat(21845);
        assertEquals(65535,
                s.getBytes(StandardCharsets.UTF_8).length,
                "the payload must be exactly 65535 UTF-8 bytes");
        return s;
    }

    private Map<String, String> businessForm() {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "business");
        f.put("companyName", "NotesWidth " + System.nanoTime());
        return f;
    }

    private long plant() {
        long id = customers.create(businessForm());
        planted.add(id);
        return id;
    }

    // ---- create(): both TEXT columns, over-width is a labelled 400 ----

    @Test
    void createOverWidthNotesCjkIsLabelled400() {
        Map<String, String> f = businessForm();
        f.put("notes", overWidthBytes());
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class, () -> customers.create(f),
                "over-width notes must be a Validation, not the "
                        + "observed Invariant 500");
        assertTrue(e.getMessage()
                        .contains("notes too long (max 65535 bytes)"),
                "the refusal names the column and the byte width: "
                        + e.getMessage());
    }

    @Test
    void createOverWidthInternalCommentsCjkIsLabelled400() {
        Map<String, String> f = businessForm();
        f.put("internalComments", overWidthBytes());
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class,
                () -> customers.create(f),
                "over-width internal_comments must be a Validation, "
                        + "not the observed Invariant 500");
        assertTrue(e.getMessage()
                        .contains("internal comments too long"
                                + " (max 65535 bytes)"),
                "the refusal names the column and the byte width: "
                        + e.getMessage());
    }

    // ---- update(): the same cap on the second write path ----

    @Test
    void updateOverWidthNotesCjkIsLabelled400() {
        long id = plant();
        Map<String, String> f = businessForm();
        f.put("notes", overWidthBytes());
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class,
                () -> customers.update(id, f),
                "over-width notes on update must be a Validation, "
                        + "not the observed Invariant 500");
        assertTrue(e.getMessage()
                        .contains("notes too long (max 65535 bytes)"),
                "the refusal names the column and the byte width: "
                        + e.getMessage());
    }

    @Test
    void updateOverWidthInternalCommentsCjkIsLabelled400() {
        long id = plant();
        Map<String, String> f = businessForm();
        f.put("internalComments", overWidthBytes());
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class,
                () -> customers.update(id, f),
                "over-width internal_comments on update must be a "
                        + "Validation, not the observed Invariant 500");
        assertTrue(e.getMessage()
                        .contains("internal comments too long"
                                + " (max 65535 bytes)"),
                "the refusal names the column and the byte width: "
                        + e.getMessage());
    }

    // ---- exactly-at-width still persists and round-trips (no over-reject) ----

    @Test
    void exactlyAtTextWidthPersistsAndRoundTrips() {
        Map<String, String> f = businessForm();
        f.put("notes", exactlyAtWidth());
        f.put("internalComments", exactlyAtWidth());
        long id = assertDoesNotThrow(() -> customers.create(f),
                "exactly-at-width TEXT must persist on both profiles");
        planted.add(id);
        CustomerService.CustomerRow row = customers.get(id);
        assertEquals(exactlyAtWidth(), row.notes(),
                "the exactly-at-width notes must round-trip");
        assertEquals(exactlyAtWidth(), row.internalComments(),
                "the exactly-at-width internal comments must "
                        + "round-trip");
    }
}