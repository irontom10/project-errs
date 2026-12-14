package net.errs.internal.util.bookshelf;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** The bookshelf browse page is a bare fragment: served directly it
 *  loaded neither htmx (search hx-* inert) nor Tailwind (classes
 *  unstyled). It must render through layout/base. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class BookshelfLayoutTest {

    @Autowired
    MockMvc mvc;

    @Test
    void browsePageServedThroughTheLayout() throws Exception {
        String html = mvc.perform(get("/internal/util/books"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("htmx.min"),
                "layout head must load htmx for the search box");
        assertTrue(html.contains("Bookshelf"), "page content must render");
    }
}
