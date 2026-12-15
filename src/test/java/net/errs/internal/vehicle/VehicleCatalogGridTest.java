package net.errs.internal.vehicle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Vehicle catalog ported to the shared ListGrid (lists-r3): the four
 *  parallel reference lists stay tabbed, each tab is a grid page with
 *  its own live form, shared head/controls/pager fragments and a
 *  shop-scoped shared count/row predicate. The unpaginated reference
 *  reads stay for the API and the add-model make dropdown. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class VehicleCatalogGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    VehicleCatalogService catalog;

    @Test
    void everyTabRendersTheSharedGrid() throws Exception {
        // Row delete forms render per row: guarantee one fixture row
        // per tab so a wiped dev database still exercises the shape.
        String run = String.valueOf(System.nanoTime());
        long make = catalog.addMake("Grid Make " + run);
        catalog.addModel(make, "Grid Model " + run);
        catalog.addEngine("Grid Engine " + run);
        catalog.addTransmission("GT-" + run, "Grid Trans " + run);
        for (var t : Map.of(
                "makes", "Search Make",
                "models", "Search Model",
                "engines", "Search Engine",
                "transmissions", "Search Code").entrySet()) {
            String html = mvc.perform(get("/system/vehicle-catalog")
                            .param("tab", t.getKey()))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(html.contains("data-live-list"),
                    t.getKey() + ": live filter form");
            assertTrue(html.contains("errs-list-body"),
                    t.getKey() + ": live result body");
            assertTrue(html.contains("errs-list-pager"),
                    t.getKey() + ": shared pager");
            assertTrue(html.contains(t.getValue()),
                    t.getKey() + ": column filter renders");
            assertTrue(html.contains(">Delete</button>"),
                    t.getKey() + ": row delete form renders");
        }
    }

    @Test
    void gridPredicateIsShopScopedAndShared() {
        // A wiped dev database may hold no engines; the fixture keeps
        // the predicate assertions independent of imported data.
        catalog.addEngine("Grid Engine " + System.nanoTime());
        var all = catalog.engineGridPage(null, 1, 500, Map.of());
        assertEquals(catalog.engines().size(), all.total(),
                "grid total matches the unpaginated engine list");
        assertTrue(all.total() > 0, "the engine fixture is listed");
        String description = (String) all.items().get(0).get("engine");
        String fragment = description.length() > 3
                ? description.substring(0, 3) : description;
        var hit = catalog.engineGridPage(fragment, 1, 500, Map.of());
        assertTrue(hit.total() > 0, "q finds a description fragment");
        var miss = catalog.engineGridPage("zzz-no-such-engine",
                1, 500, Map.of());
        assertEquals(0, miss.total(), "q search shares the predicate");
        var one = catalog.engineGridPage(null, 1, 1, Map.of());
        assertEquals(1, one.items().size());
        assertEquals(all.total(), one.pages(),
                "1-row pages report one page per record");
    }

    @Test
    void tabStateKeepsTheFilterAcrossPagination() throws Exception {
        String html = mvc.perform(get("/system/vehicle-catalog")
                        .param("tab", "engines").param("page", "2")
                        .param("order", "engine:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("name=\"tab\""),
                "the grid form carries the active tab");
        assertTrue(html.contains("value=\"engine:asc\""),
                "the sort button toggles to the opposite direction");
    }
}