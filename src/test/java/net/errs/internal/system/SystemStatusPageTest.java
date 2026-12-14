package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** The status page renders through layout/base with bare fragment
 *  names (header.html/footer.html define no named fragments) and a
 *  title, so the header shows "Project Errs System Status" instead of
 *  falling back with an empty title span. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class SystemStatusPageTest {

    @Autowired
    MockMvc mvc;

    @Test
    void statusPageRendersHeaderWithTitle() throws Exception {
        String html = mvc.perform(get("/internal/system/status"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("<span>System Status</span>"),
                "header title must render");
        assertTrue(html.contains("htmx.min"),
                "layout head must load htmx");
    }
}
