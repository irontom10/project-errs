package net.errs.internal.canned;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Canned job mutations validate their input against the schema:
 *  bad line kind/quantity 400 (were CHECK/FK 500s), missing jobs 404
 *  on line-add, deactivate and the update path (were silent
 *  success-for-no-row). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CannedValidationTest {

    private static final long MISSING = 999999999L;

    @Autowired
    MockMvc mvc;
    @Autowired
    CannedJobsService canned;

    private long newJob() {
        return canned.saveCannedJob(Map.of(
                "code", "CV-" + System.nanoTime(),
                "name", "Canned Validation",
                "active", "true"));
    }

    @Test
    void addLineValidatesKindAndQuantityAndJob() {
        long id = newJob();
        assertThrows(ErrsException.Validation.class,
                () -> canned.addLine(id,
                        Map.of("kind", "bogus", "description", "x")));
        assertThrows(ErrsException.Validation.class,
                () -> canned.addLine(id, Map.of("kind", "part",
                        "description", "x", "quantity", "0")));
        assertThrows(ErrsException.Validation.class,
                () -> canned.addLine(id, Map.of("kind", "part",
                        "description", "x", "quantity", "abc")));
        assertThrows(ErrsException.NotFound.class,
                () -> canned.addLine(MISSING,
                        Map.of("kind", "part", "description", "x")));
        // Schema kinds all accepted.
        canned.addLine(id, Map.of("kind", "sublet", "description", "s"));
        canned.addLine(id, Map.of("kind", "fee", "description", "f"));
    }

    @Test
    void deactivateAndSaveRejectMissingJobs() {
        assertThrows(ErrsException.NotFound.class,
                () -> canned.deactivate(MISSING));
        Map<String, String> form = new HashMap<>();
        form.put("name", "Stale tab edit");
        form.put("cannedJobId", String.valueOf(MISSING));
        assertThrows(ErrsException.NotFound.class,
                () -> canned.saveCannedJob(form));
        long id = newJob();
        canned.deactivate(id); // existing job: ok
    }

    @Test
    void httpRoutesSurfaceTheKinds() throws Exception {
        long id = newJob();
        mvc.perform(post("/canned/" + id + "/lines")
                .param("kind", "bogus").param("description", "x"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/canned/" + id + "/lines")
                .param("kind", "labor").param("description", "Oil change")
                .param("quantity", "1"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/canned/delete")
                .param("cannedJobId", String.valueOf(MISSING)))
                .andExpect(status().isNotFound());
    }
}
