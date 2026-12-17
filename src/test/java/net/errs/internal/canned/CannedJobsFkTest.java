package net.errs.internal.canned;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** FIXES-FK HANDOFF fix: canned_job_lines carried raw part_id /
 *  labor_code_id into fk_canned_lines_part / fk_canned_lines_labor
 *  (Invariant 500). addLine now validates both refs at the edge
 *  (Validation 400); the kind/quantity/job guards and the real-ref
 *  happy path keep their baselines. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CannedJobsFkTest {

    private static final long MISSING = 999999999L;

    @Autowired
    CannedJobsService canned;
    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;

    private long newJob(String run) {
        return canned.saveCannedJob(Map.of(
                "code", "CFK-" + run, "name", "Canned FK fixture",
                "active", "true"));
    }

    @Test
    void bogusRefsRejectedBeforeInsertAndRealRefsInsert() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long job = newJob(run);
        long part;
        long labor;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description)"
                     + " VALUES (?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "CFKP-" + run);
            ps.setString(2, "canned FK fixture");
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                part = keys.getLong(1);
            }
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO labor_codes (code, title)"
                     + " VALUES (?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "CFKL-" + run);
            ps.setString(2, "canned FK fixture labor");
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                labor = keys.getLong(1);
            }
        }
        try {
            assertThrows(ErrsException.Validation.class,
                    () -> canned.addLine(job, Map.of("kind", "part",
                            "partId", String.valueOf(MISSING),
                            "description", "dangling part")));
            assertThrows(ErrsException.Validation.class,
                    () -> canned.addLine(job, Map.of("kind", "labor",
                            "laborCodeId", String.valueOf(MISSING),
                            "description", "dangling labor")));
            // HTTP surfaces the 400 through the shared contract.
            mvc.perform(post("/canned/" + job + "/lines")
                    .param("kind", "part")
                    .param("partId", String.valueOf(MISSING))
                    .param("description", "x"))
                    .andExpect(status().isBadRequest());
            // Happy path: real refs insert.
            canned.addLine(job, Map.of("kind", "part",
                    "partId", String.valueOf(part), "quantity", "1",
                    "description", "fixture part line"));
            canned.addLine(job, Map.of("kind", "labor",
                    "laborCodeId", String.valueOf(labor), "quantity", "1",
                    "description", "fixture labor line"));
            var detail = canned.detail(job);
            @SuppressWarnings("unchecked")
            var lines = (java.util.List<Map<String, Object>>)
                    detail.get("lines");
            assertEquals(2, lines.size());
            // Rollback guard: no line was written for the rejected refs.
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "SELECT COUNT(*) FROM canned_job_lines"
                         + " WHERE canned_job_id = ? AND part_id = ?")) {
                ps.setLong(1, job);
                ps.setLong(2, MISSING);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(0, rs.getLong(1));
                }
            }
        } finally {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM canned_job_lines"
                         + " WHERE canned_job_id = ?")) {
                ps.setLong(1, job);
                ps.executeUpdate();
            }
            canned.deactivate(job);
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM canned_jobs WHERE canned_job_id = ?")) {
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
                         "DELETE FROM labor_codes WHERE labor_code_id = ?")) {
                ps.setLong(1, labor);
                ps.executeUpdate();
            }
        }
    }
}
