package net.errs.internal;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** CONVENTIONS §1 page skeleton: every a2k page carries the statusbar
 *  replace. These pages had head+menubar+titlebar but dropped it.
 *  (group-form and mileconfirm carry the fix too; they need a
 *  fixture-bound route — /parts/groups/{id} edit — or the mileage
 *  confirm prompt — to render.) fx-probe-reminders: /reminders/labor
 *  (frmCRLaborSel picker) joined the list — same dropped-statusbar
 *  class as the original four; its siblings in the reminders module
 *  all carried the fragment. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class TemplateSkeletonTest {

    @Autowired
    MockMvc mvc;

    @Test
    void pagesCarryTheStatusbar() throws Exception {
        for (String url : new String[] {"/parts/groups", "/parts/usage",
                "/system/zip-codes", "/system/vehicle-catalog",
                "/reminders/labor"}) {
            String html = mvc.perform(get(url))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(html.contains("a2k-statusbar"),
                    url + " must render the statusbar fragment");
        }
    }
}
