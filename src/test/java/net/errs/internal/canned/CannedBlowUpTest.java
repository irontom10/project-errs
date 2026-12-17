package net.errs.internal.canned;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Legacy frmCannedPartsBlowUp / frmCannedLaborBlowUp (kind-specific
 *  windows over the consolidated grid) and frmCannedConfirm
 *  ('Canned Job Conformation' with the matched vehicle fields).
 *  Fixture-tagged and self-cleaning. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CannedBlowUpTest {

    @Autowired
    CannedJobsService canned;
    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;

    private long fixturePart(String number) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description)"
                     + " VALUES (?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, number);
            ps.setString(2, "blow-up fixture part");
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long fixtureLabor(String code) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO labor_codes (code, title)"
                     + " VALUES (?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, code);
            ps.setString(2, "blow-up fixture labor");
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    @Test
    void blowUpsSplitByKindAndConfirmShowsMatchedVehicle()
            throws Exception {
        String run = String.valueOf(System.nanoTime());
        long part = fixturePart("CBP-" + run);
        long labor = fixtureLabor("CBL-" + run);
        long job = canned.saveCannedJob(Map.of(
                "code", "CBU-" + run, "name", "Canned blow-up fixture",
                "description", "blow-up fixture job",
                "manufacturer", "ACME", "model", "X" + run,
                "yearFrom", "2020", "yearTo", "2024",
                "active", "true"));
        try {
            canned.addLine(job, Map.of("kind", "part",
                    "partId", String.valueOf(part),
                    "description", "BlowUpPart " + run,
                    "quantity", "2", "priceOverride", "10.50"));
            canned.addLine(job, Map.of("kind", "labor",
                    "laborCodeId", String.valueOf(labor),
                    "description", "BlowUpLabor " + run,
                    "quantity", "1", "priceOverride", "20.00"));
            canned.addLine(job, Map.of("kind", "part",
                    "description", "BlowUpFree " + run,
                    "quantity", "1", "priceOverride", "1.00"));

            // Parts blow-up: part lines only, labor excluded.
            mvc.perform(get("/canned/" + job + "/parts"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers
                                    .containsString("BlowUpPart " + run)))
                    .andExpect(content().string(
                            org.hamcrest.Matchers
                                    .containsString("BlowUpFree " + run)))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.not(org.hamcrest.Matchers
                                    .containsString("BlowUpLabor "
                                            + run))));
            // Labor blow-up: the inverse.
            mvc.perform(get("/canned/" + job + "/labor"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers
                                    .containsString("BlowUpLabor " + run)))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.not(org.hamcrest.Matchers
                                    .containsString("BlowUpPart "
                                            + run))));
            // The detail toolbar links both windows.
            mvc.perform(get("/canned/" + job))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "/canned/" + job + "/parts")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "/canned/" + job + "/labor")));

            // frmCannedConfirm: the conformation surface with the
            // matched vehicle fields (manufacturer/model/year range).
            mvc.perform(get("/canned/" + job)
                    .param("imported", "7"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "Canned Job was imported"
                                            + " successfully")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString("ACME")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "X" + run)))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "/workorders/7")));
            // Baseline: no flag, no dialog.
            mvc.perform(get("/canned/" + job))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers.not(org.hamcrest.Matchers
                                    .containsString(
                                            "Canned Job was imported"))));
        } finally {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM canned_job_lines"
                         + " WHERE canned_job_id = ?")) {
                ps.setLong(1, job);
                ps.executeUpdate();
            }
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM canned_jobs"
                         + " WHERE canned_job_id = ?")) {
                ps.setLong(1, job);
                ps.executeUpdate();
            }
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM parts WHERE part_id = ?")) {
                ps.setLong(1, part);
                ps.executeUpdate();
            }
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM labor_codes"
                         + " WHERE labor_code_id = ?")) {
                ps.setLong(1, labor);
                ps.executeUpdate();
            }
        }
    }
}
