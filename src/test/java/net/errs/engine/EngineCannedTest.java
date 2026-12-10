package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.Map;
import net.errs.internal.canned.CannedJobsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** Canned jobs CRUD, lines, copy-to-WO. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineCannedTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    CannedJobsService canned;

    private MvcResult call(String url, Object body, int expected)
            throws Exception {
        return mvc.perform(post(url)
                .contentType("application/json")
                .content(mapper.writeValueAsString(body)))
                .andExpect(status().is(expected))
                .andReturn();
    }

    @Test
    void cannedJobCrudAndLines() throws Exception {
        String code = "TESTCAN-" + System.nanoTime();
        MvcResult created = call("/api/v1/canned",
                Map.of("code", code, "name", "Test Canned Job",
                        "active", "true"), 200);
        long jobId = Long.parseLong(created.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));
        assertTrue(jobId > 0);

        // add line
        call("/api/v1/canned/" + jobId + "/lines",
                Map.of("kind", "labor", "description", "Oil change",
                        "quantity", "1", "priceOverride", "29.99"), 200);

        var detail = canned.detail(jobId);
        assertTrue(((java.util.List<?>) detail.get("lines")).size() > 0);

        // duplicate code rejected
        call("/api/v1/canned",
                Map.of("code", code, "name", "Dup"), 409);

        // blank name rejected
        call("/api/v1/canned", Map.of("name", ""), 400);
    }

    @Test
    void pagesRender() throws Exception {
        mvc.perform(get("/canned")).andExpect(status().isOk());
        mvc.perform(get("/canned/new")).andExpect(status().isOk());
    }
}