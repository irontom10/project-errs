package net.errs.internal.workorder;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Round-8 parity: legacy frmStrdRec / frmStrdRecQL — the standard
 * recommendations library (tblStandardRecommendations: RecTitle
 * Text(50) / RecDetail Memo(255); corpus 29451-29520 datasheet over
 * SELECT DISTINCTROW RecID, RecTitle, RecDetail). Migration 0019
 * creates the ERRS counterpart empty (0 legacy rows in the shop MDB).
 * Fixtures are planted per-test and removed in cleanup.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderStandardRecommendationsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    javax.sql.DataSource ds;
    @Autowired
    StandardRecommendationsService library;

    private final List<Long> ids = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : ids) {
            exec("DELETE FROM standard_recommendations"
                    + " WHERE recommendation_id = ?", id);
        }
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private long create(String title, String detail) throws Exception {
        long id = library.create(java.util.Map.of(
                "title", title, "detail", detail));
        ids.add(id);
        return id;
    }

    @Test
    void libraryPageRendersTheDatasheetChrome() throws Exception {
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", "R8SRZZZNOMATCH"))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/workorder/"
                        + "standard-recommendations"))
                .andExpect(content().string(
                        containsString("Standard Recommendations")))
                .andExpect(content().string(
                        containsString("Recommendation Title")))
                .andExpect(content().string(
                        containsString("Recommendation Detail")))
                .andExpect(content().string(containsString(
                        "No standard recommendations yet.")));
    }

    @Test
    void createAppearsInTheLibrary() throws Exception {
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", "R8SRNW")
                        .param("detail", "R8SRNW detail"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        "/workorders/standard-recommendations"));
        long id;
        try (Connection c = ds.getConnection();
             java.sql.Statement s = c.createStatement();
             java.sql.ResultSet rs = s.executeQuery(
                     "SELECT recommendation_id FROM standard_recommendations"
                     + " WHERE rec_title = 'R8SRNW'")) {
            assertTrue(rs.next(), "created recommendation missing");
            id = rs.getLong(1);
        }
        ids.add(id);
        mvc.perform(get("/workorders/standard-recommendations"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("R8SRNW")))
                .andExpect(content().string(
                        containsString("R8SRNW detail")));
    }

    @Test
    void updateAndDeletePersist() throws Exception {
        long id = create("R8SRUP", "old detail");
        mvc.perform(post("/workorders/standard-recommendations/" + id)
                        .param("title", "R8SRUP")
                        .param("detail", "new detail"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        "/workorders/standard-recommendations"));
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", "R8SRUP"))
                .andExpect(content().string(containsString("new detail")))
                .andExpect(content().string(not(
                        containsString("old detail"))));
        mvc.perform(post("/workorders/standard-recommendations/" + id
                        + "/delete"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", "R8SRUP"))
                .andExpect(content().string(containsString(
                        "No standard recommendations yet.")));
    }

    @Test
    void searchNarrowsByTitleAndDetail() throws Exception {
        create("R8SRA", "alpha detail");
        create("R8SRB", "bravo detail");
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", "R8SRA"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("R8SRA")))
                .andExpect(content().string(not(
                        containsString("R8SRB"))));
        mvc.perform(get("/workorders/standard-recommendations")
                        .param("q", "bravo"))
                .andExpect(content().string(containsString("R8SRB")))
                .andExpect(content().string(not(
                        containsString("R8SRA"))));
    }

    @Test
    void fieldCapsKeepThe400Contract() throws Exception {
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", "t".repeat(51))
                        .param("detail", "d"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", "t")
                        .param("detail", "d".repeat(256)))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        mvc.perform(post("/workorders/standard-recommendations")
                        .param("title", " ")
                        .param("detail", "d"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
    }

    @Test
    void unknownIdsKeepThe404Contract() throws Exception {
        mvc.perform(post("/workorders/standard-recommendations/999999999")
                        .param("title", "t")
                        .param("detail", "d"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
        mvc.perform(post("/workorders/standard-recommendations/999999999"
                        + "/delete"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
    }

    @Test
    void woDetailRecommendationsPanelDropsTheLibraryLink() throws Exception {
        // plant a minimal WO to render the detail page
        long cid = -1;
        long wo = -1;
        try {
            cid = exec2("INSERT INTO customers (customer_kind,"
                    + " first_name, last_name) VALUES ('person',"
                    + " 'R8SRW', 'Person')");
            wo = exec2("INSERT INTO work_orders (shop_id,"
                    + " work_order_number, customer_id, status, received_at)"
                    + " VALUES ((SELECT shop_id FROM shops LIMIT 1),"
                    + " ?, ?, 'open', NOW(6))",
                    "R8SRW" + (System.nanoTime() % 1000000), cid);
            String html = mvc.perform(get("/workorders/" + wo))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertTrue(html.contains("name=\"recommendations\""),
                    "WO detail recommendations panel carries the note form");
            assertFalse(html.contains("/workorders/standard-recommendations"),
                    "the Standard Recommendations library link is gone "
                    + "(Jesse Dec 17: remove it; the library page itself stays)");
        } finally {
            if (wo > 0) {
                exec("DELETE FROM work_orders WHERE work_order_id = ?", wo);
            }
            if (cid > 0) {
                exec("DELETE FROM customers WHERE customer_id = ?", cid);
            }
        }
    }

    /** Minimal INSERT helper returning the generated key. */
    private long exec2(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql,
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (java.sql.ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
