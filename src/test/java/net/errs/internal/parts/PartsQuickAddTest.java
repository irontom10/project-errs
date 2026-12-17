package net.errs.internal.parts;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** kb/07 Quick Add &Setup: the PO datasheet hands the not-found
 *  part number to the full part form, which opens prefilled with
 *  it (return-to-origin is the new tab). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PartsQuickAddTest {

    @Autowired
    MockMvc mvc;

    @Test
    void newFormPrefillsTheHandedOverPartNumber() throws Exception {
        mvc.perform(get("/parts/new").param("number", "QA-PART-1"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString(
                                "value=\"QA-PART-1\"")));
        // Baseline: without the parameter the form is empty.
        mvc.perform(get("/parts/new"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers
                                .containsString("value=\"QA-PART-1\""))));
    }
}
