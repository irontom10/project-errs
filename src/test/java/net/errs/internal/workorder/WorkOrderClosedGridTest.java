package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Closed Workorders runs on the shared list grid: 200 + grid model
 *  shape + search, date, paid-scope, engine-total and sort assertions
 *  (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderClosedGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    WorkOrderViewService view;
    @Autowired
    javax.sql.DataSource ds;

    private long anyCustomer() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT MIN(customer_id) FROM customers");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long wo(String run, String suffix, String status,
                    String received, String taxRate) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO work_orders (work_order_number,"
                     + " shop_id, customer_id, status, received_at,"
                     + " sales_tax_rate) VALUES (?, 363, ?, ?, ?, ?)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "Grid WOC " + suffix + run);
            ps.setLong(2, anyCustomer());
            ps.setString(3, status);
            ps.setString(4, received);
            ps.setString(5, taxRate);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private void labor(long woId, String hours, String rate)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO work_order_labor (work_order_id,"
                     + " line_number, description, estimated_hours,"
                     + " hourly_rate, taxable) VALUES (?, 1,"
                     + " 'grid fixture line', ?, ?, 0)")) {
            ps.setLong(1, woId);
            ps.setString(2, hours);
            ps.setString(3, rate);
            ps.executeUpdate();
        }
    }

    private void cleanup(String run) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE wol FROM work_order_labor wol"
                     + " JOIN work_orders w"
                     + " ON w.work_order_id = wol.work_order_id"
                     + " WHERE w.work_order_number LIKE"
                     + " CONCAT('Grid WOC %', ?)")) {
            ps.setString(1, run);
            ps.executeUpdate();
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM work_orders WHERE"
                     + " work_order_number LIKE CONCAT('Grid WOC %', ?)")) {
            ps.setString(1, run);
            ps.executeUpdate();
        }
    }

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/workorders/closed"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("frmOCPaidList"),
                "the legacy paid/unpaid filters must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(9, ((java.util.List<?>) model.get("columns")).size(),
                "nine grid columns are defined");
        assertEquals("number:desc",
                ((net.errs.common.web.ListGrid.Sort) model.get("sort"))
                        .value(),
                "the closed list must open newest-first");
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void searchScopesTotalsAndSortsApply() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long woA = wo(run, "A", "completed", "2024-06-15 10:00:00", "0");
        long woB = wo(run, "B", "invoiced", "2024-06-16 10:00:00", "0");
        labor(woA, "2", "50");
        labor(woB, "1", "75");
        try {
            var filtered = view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC A" + run));
            assertEquals(1, filtered.total(),
                    "the WO number filter must match the fixture literally");
            assertEquals(0, filtered.items().get(0).total()
                    .compareTo(new BigDecimal("100.00")),
                    "the displayed total must be the engine math");

            var q = view.closedGridPage(1, 500,
                    Map.of("q", "Grid WOC "));
            assertEquals(2, q.total(),
                    "the general search must match both fixtures");
            assertTrue(q.items().stream().allMatch(r ->
                    java.util.List.of("completed", "invoiced",
                            "closed").contains(r.status())),
                    "the closed status scope must hold");

            // Inclusive date range plus the legacy from/to pair.
            assertEquals(1, view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC",
                            "f_receivedMin", "2024-06-15",
                            "f_receivedMax", "2024-06-15")).total(),
                    "the received date range must include the end day");
            assertEquals(1, view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC",
                            "from", "2024-06-15",
                            "to", "2024-06-15")).total(),
                    "the legacy date pair must bound one fixture");
            assertEquals(0, view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC",
                            "from", "2024-06-17")).total(),
                    "a start after every fixture must drop all out");

            // Paid scope: the fixtures carry no invoices, so neither
            // paid nor unpaid may list them.
            assertEquals(0, view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC",
                            "paid", "paid")).total(),
                    "an invoice-less WO is not paid");
            assertEquals(0, view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC",
                            "paid", "unpaid")).total(),
                    "an invoice-less WO is not unpaid either");

            // Total sorts by the engine-faithful SQL expression.
            var asc = view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC",
                            "order", "total:asc"));
            assertEquals(0, asc.items().get(0).total()
                    .compareTo(new BigDecimal("75.00")),
                    "total:asc must lead with the 1h x 75 fixture");
            var desc = view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC",
                            "order", "total:desc"));
            assertEquals(0, desc.items().get(0).total()
                    .compareTo(new BigDecimal("100.00")),
                    "total:desc must lead with the 2h x 50 fixture");

            var byNumber = view.closedGridPage(1, 500,
                    Map.of("f_number", "Grid WOC",
                            "order", "number:asc"));
            assertTrue(byNumber.items().get(0).number()
                    .startsWith("Grid WOC A"),
                    "number:asc must sort the fixtures A before B");
        } finally {
            cleanup(run);
        }
    }

    @Test
    void invertedLegacyRangeIsRejectedAtTheServiceEdge() {
        // QA round-2 follow-up: the page-level from/to pair carries
        // the same min>max contract as the grid's column date filters
        // (matrix P4/P9) — an inverted range is a 400 Validation,
        // never a silent empty page. Both list surfaces enforce it.
        var ex = assertThrows(
                net.errs.engine.ErrsException.Validation.class,
                () -> view.closedGridPage(1, 500,
                        Map.of("from", "2024-06-17",
                                "to", "2024-06-15")));
        assertEquals("from: start exceeds end", ex.getMessage());
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> view.closedList(null, "2024-06-17",
                        "2024-06-15", "", 10));
    }
}