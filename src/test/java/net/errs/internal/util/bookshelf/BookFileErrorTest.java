package net.errs.internal.util.bookshelf;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Bad bookshelf file paths map to the error contract: missing file
 *  404, escaping path 400 — not 500 stack traces (resolveFile threw
 *  NoSuchFileException/IllegalArgumentException through a bare
 *  "throws Exception"). The BROWSE surface carries the same contract:
 *  a browsing path that escapes the bookshelf root is bad input
 *  (400), never an Invariant 500 (QA-probe D1). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class BookFileErrorTest {

    @Autowired
    MockMvc mvc;

    @Test
    void missingFileIs404AndEscapingPathIs400() throws Exception {
        mvc.perform(get("/internal/util/books/file")
                .param("path", "__nope__.txt"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/internal/util/books/file")
                .param("path", "../escape.txt"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void browseEscapePathIs400NotInvariant500() throws Exception {
        mvc.perform(get("/internal/util/books")
                .param("path", "../escape"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/internal/util/books")
                .param("path", "sub/../../escape"))
                .andExpect(status().isBadRequest());
    }
}
