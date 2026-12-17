package net.errs.internal.reports;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** legacy frmSelectLabel (pCols/pStart label-sheet selection) +
 *  frmPLGroups (cboPartGroup/cboLaborGroup + finished range) now have
 *  real criteria surfaces feeding the parts-barcode label feed and
 *  the PL-groups report. Fixture-tagged and self-cleaning. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ReportLabelSheetTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;

    @Test
    void labelSelectionAndPlGroupsCriteriaRenderWithRealData()
            throws Exception {
        String run = String.valueOf(System.nanoTime());
        long part;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description, sku)"
                     + " VALUES (?, ?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "LBL-" + run);
            ps.setString(2, "label sheet fixture");
            ps.setString(3, "LBLSKU-" + run);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                part = keys.getLong(1);
            }
        }
        try {
            // frmSelectLabel surface: the parts-barcode view offers
            // the selection criteria (range, category, search, pCols,
            // pStart) instead of an inert dialog.
            mvc.perform(get("/reports/view/parts-barcode"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "Part # from")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "Labels per row")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "First label #")));

            // The label sheet prints with real rows: pCols=2 labels
            // per row starting at #5.
            mvc.perform(get("/reports/print/parts-barcode")
                    .param("q", "LBLSKU-" + run)
                    .param("pCols", "2")
                    .param("pStart", "5"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "labels per row, starting at #")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    ">2</span>")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "LBL-" + run)))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(">5</b>")));
            // Baseline: without pCols the flat table renders.
            mvc.perform(get("/reports/print/parts-barcode")
                    .param("q", "LBLSKU-" + run))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "LBLSKU-" + run)))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.not(org.hamcrest.Matchers
                                    .containsString("labels per row"))));

            // frmPLGroups surface: scope (PartsSub/LaborSub/All) +
            // group combo; the finished range is the generic
            // From/To fields.
            mvc.perform(get("/reports/view/pl-groups"))
                    .andExpect(status().isOk())
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "Parts (PartsSub)")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "Labor (LaborSub)")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "Group code / name")))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString(
                                    "name=\"from\"")));
        } finally {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM parts WHERE part_id = ?")) {
                ps.setLong(1, part);
                ps.executeUpdate();
            }
        }
    }
}
