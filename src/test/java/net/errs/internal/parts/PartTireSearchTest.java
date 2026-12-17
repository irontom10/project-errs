package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Tire search (legacy frmOnHand "Limit to Tires" cboTires +
 *  frmTireQE / frmTireSearchWO TireSize LIKE queries): the parts
 *  list gains a tires=on restriction over the is_tire column that
 *  ERRS already carries (14 tire parts imported). Fixture-tagged
 *  and self-cleaning. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PartTireSearchTest {

    @Autowired
    PartService parts;
    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;

    private long part(String number, boolean tire, String size)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description,"
                     + " is_tire, tire_size) VALUES (?, ?, ?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, number);
            ps.setString(2, "tire fixture " + number);
            ps.setBoolean(3, tire);
            ps.setString(4, size);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    @Test
    void limitToTiresRestrictsTheList() throws Exception {
        String run = String.valueOf(System.nanoTime());
        String tireNo = "TIRE-" + run;
        String plainNo = "PLAIN-" + run;
        try {
            part(tireNo, true, "235/75R15");
            part(plainNo, false, null);

            // The dev catalog holds 14k+ parts: narrow every query
            // with the run token both fixture numbers carry.
            Map<String, String> f = new HashMap<>();
            f.put("q", run);
            f.put("tires", "on");
            var only = parts.searchPage(f, false, 1, 500).items();
            assertTrue(only.stream().anyMatch(r ->
                    r.partNumber().equals(tireNo)),
                    "is_tire part is listed");
            assertTrue(only.stream().noneMatch(r ->
                    r.partNumber().equals(plainNo)),
                    "non-tire part is excluded");

            // Tire-size filter combines with the restriction.
            f.put("tireSize", "235/75");
            var sized = parts.searchPage(f, false, 1, 500).items();
            assertEquals(1, sized.stream().filter(r ->
                    r.partNumber().equals(tireNo)).count());

            // Baseline: no restriction lists both.
            Map<String, String> all = new HashMap<>();
            all.put("q", run);
            var both = parts.searchPage(all, false, 1, 500).items();
            assertTrue(both.stream().anyMatch(r ->
                    r.partNumber().equals(tireNo)));
            assertTrue(both.stream().anyMatch(r ->
                    r.partNumber().equals(plainNo)));

            // The page renders the same restriction.
            mvc.perform(get("/parts").param("tires", "on")
                    .param("q", run))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(tireNo)))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.not(org.hamcrest.Matchers
                                    .containsString(plainNo))));
        } finally {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM parts WHERE part_number IN (?, ?)")) {
                ps.setString(1, tireNo);
                ps.setString(2, plainNo);
                ps.executeUpdate();
            }
        }
    }
}
