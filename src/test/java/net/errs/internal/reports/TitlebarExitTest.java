package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Shared titlebar Exit control (QA item 4) regression.
 *  Every a2k window page renders the titlebar fragment; the fragment
 *  must carry the Exit control (A2K toolbtn look, right-aligned)
 *  without dropping the window title text. The reports pages are the
 *  in-domain renderers of the shared fragment. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class TitlebarExitTest {

    @Autowired MockMvc mvc;

    @Test
    void titlebarCarriesExitWithoutLosingTheTitle() throws Exception {
        String html = mvc.perform(get("/reports"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("Reports / Marketing"),
                "window title text still renders");
        assertTrue(html.contains("class=\"a2k-titlebar\""),
                "titlebar element intact");
        assertTrue(html.contains("a2k-toolbtn a2k-titlebar-exit"),
                "Exit control is an A2K toolbtn in the titlebar");
        assertTrue(html.contains(">Exit</button>"),
                "Exit control labeled Exit");
        assertTrue(html.contains("history.back()"),
                "Exit goes back when history exists");
        assertTrue(html.contains("location.href = '/'"),
                "Exit falls back to the A2K desktop with no history");
    }

    @Test
    void everyReportsSurfaceCarriesExit() throws Exception {
        for (String url : new String[] {"/reports",
                "/reports/view/ar-customer-list", "/reports/AR"}) {
            String html = mvc.perform(get(url))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(html.contains("a2k-titlebar-exit"),
                    url + " renders the titlebar Exit control");
        }
    }
}
