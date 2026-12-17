package net.errs.internal.estimate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.labor.LaborService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Round-8 parity D: legacy frmQELaborTypeSearch (corpus 19856-19990:
 *  txtLaborType "Labor Type ID" / txtTitle "Labor Type Search By" +
 *  cmdSearch over lstMatches) is the in-flow labor-type fragment
 *  search on the QE line form. The picker narrows to the matched
 *  subset instead of the full catalog select; an empty filter keeps
 *  the full picker. Fixtures are planted per-test and removed in
 *  cleanup (never asserted against ambient data). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EstimateLaborSearchTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    LaborService labor;
    @Autowired
    ShopContext shop;

    private final String run = String.valueOf(
            System.nanoTime() % 100000000L);
    private final List<Long> codeIds = new ArrayList<>();
    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> estIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : codeIds) {
            exec("DELETE FROM labor_codes WHERE labor_code_id = ?", id);
        }
        for (long id : estIds) {
            exec("DELETE FROM estimates WHERE estimate_id = ?", id);
        }
        for (long id : custIds) {
            exec("DELETE FROM customer_contacts WHERE customer_id = ?", id);
            exec("DELETE FROM customers WHERE customer_id = ?", id);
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

    private long plantCode(String suffix, String title) {
        long id = labor.createCode(new LaborService.CodeRequest(
                "ZQE" + run + suffix, title, null, null, true, true,
                null));
        codeIds.add(id);
        return id;
    }

    private long plantEstimate() throws Exception {
        long cid = customers.create(Map.of(
                "customerKind", "person",
                "firstName", "ZQE" + run, "lastName", "LaborSearch"));
        custIds.add(cid);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO estimates (estimate_number, shop_id,"
                     + " customer_id, problem) VALUES (?, ?, ?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "ZQE" + run);
            ps.setLong(2, shop.shopId());
            ps.setLong(3, cid);
            ps.setString(4, "labor search probe");
            ps.executeUpdate();
            try (java.sql.ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                long id = rs.getLong(1);
                estIds.add(id);
                return id;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private List<LaborService.CodeRow> picker(long est, String lq)
            throws Exception {
        var result = mvc.perform(get("/estimates/" + est)
                .param("lq", lq))
                .andExpect(status().isOk()).andReturn();
        Object attr = result.getModelAndView().getModel()
                .get("laborCodes");
        assertTrue(attr instanceof List,
                "the QE detail model carries the labor picker");
        return (List<LaborService.CodeRow>) attr;
    }

    @Test
    void fragmentNarrowsTheLaborPicker() throws Exception {
        long a = plantCode("A", "Zqe Alpha Brake Job");
        long b = plantCode("B", "Zqe Beta Alignment");
        long est = plantEstimate();

        List<LaborService.CodeRow> picked = picker(est, "ZQE" + run + "A");
        assertTrue(picked.stream().anyMatch(r -> r.laborCodeId() == a),
                "the matching code survives the fragment search");
        assertFalse(picked.stream().anyMatch(r -> r.laborCodeId() == b),
                "non-matching codes drop out of the picker");

        String html = mvc.perform(get("/estimates/" + est)
                .param("lq", "ZQE" + run + "A"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("Zqe Alpha Brake Job"),
                "the match renders in the picker");
        assertFalse(html.contains("Zqe Beta Alignment"),
                "the non-match is filtered out of the rendered picker");
    }

    @Test
    void emptyFragmentKeepsTheFullPicker() throws Exception {
        long a = plantCode("A", "Zqe Alpha Brake Job");
        long b = plantCode("B", "Zqe Beta Alignment");
        long est = plantEstimate();

        List<LaborService.CodeRow> picked = picker(est, "");
        assertTrue(picked.stream().anyMatch(r -> r.laborCodeId() == a)
                && picked.stream().anyMatch(r -> r.laborCodeId() == b),
                "an empty search keeps both codes in the picker");
    }
}
