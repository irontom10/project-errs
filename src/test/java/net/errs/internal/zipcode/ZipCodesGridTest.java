package net.errs.internal.zipcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Zip codes ported to the shared ListGrid: live-filter form, shared
 *  head/controls/pager fragments, shop-scoped shared count/row
 *  predicate, legacy q search fed into it, inline row edit/delete
 *  forms outside the grid form. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ZipCodesGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ZipCodeService zips;

    @Test
    void zipCodesRenderTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/system/zip-codes"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Zip"), "column filter renders");
        assertTrue(html.contains(">Save</button>"),
                "inline row edit form renders");
        assertTrue(html.contains(">Delete</button>"),
                "row delete form renders");
        assertTrue(html.contains("Add Zip Code"),
                "the add form still renders");
    }

    @Test
    void gridPredicateIsShopScopedAndShared() {
        var all = zips.gridPage(null, 1, 500, Map.of());
        assertEquals(zips.list(null).size(), all.total(),
                "grid total matches the unpaginated shop zip list");
        assertTrue(all.total() > 0, "dev data has zip codes");
        String city = (String) all.items().get(0).get("city");
        String fragment = city != null && city.length() > 3
                ? city.substring(0, 3) : city;
        var hit = zips.gridPage(fragment, 1, 500, Map.of());
        assertTrue(hit.total() > 0, "q finds a city fragment");
        var miss = zips.gridPage("zzz-no-such-zip", 1, 500, Map.of());
        assertEquals(0, miss.total(), "q search shares the predicate");
        var one = zips.gridPage(null, 1, 1, Map.of());
        assertEquals(1, one.items().size());
        assertEquals(all.total(), one.pages(),
                "1-row pages report one page per record");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/system/zip-codes").param("order", "zip:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"zip:asc\""),
                "the sort button toggles to the opposite direction");
    }

    @Test
    void usZipSeedLoadsTheMassiveDataset() {
        var all = zips.gridPage(null, 1, 1, Map.of());
        assertTrue(all.total() > 40000,
                "vendored US seed loaded (got " + all.total() + " zips)");
    }

    @Test
    void lookupSuggestsCityStateForASeededZip() throws Exception {
        String json = mvc.perform(get("/api/v1/zip-codes/lookup/90210"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(json.contains("\"city\":\"Beverly Hills\""), json);
        assertTrue(json.contains("\"state\":\"CA\""), json);
    }

    @Test
    void customerAddressFormWiresZipAutocomplete() throws Exception {
        String html = mvc.perform(get("/customers/1"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-zip-autocomplete"),
                "postal input opts into zip autofill");
        assertTrue(html.contains("errs-zip-autocomplete"),
                "the autofill script is linked");
    }

    @Test
    void otherAddressSurfacesWireZipAutocomplete() throws Exception {
        for (String url : new String[]{"/vendors/new", "/system/settings"}) {
            String html = mvc.perform(get(url))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(html.contains("data-zip-autocomplete"),
                    url + " postal input opts into zip autofill");
            assertTrue(html.contains("errs-zip-autocomplete"),
                    url + " links the autofill script");
        }
    }

    @Test
    void oversizedZipFieldsAreRejectedAtTheEdge() {
        // QA-3: same edge contract as the catalog write paths —
        // input longer than the column width (zip 20, city 64,
        // state 8, state_name 64; portable-v1.sql == MySQL) must be
        // a 400-class Validation instead of a strict-mode 500.
        assertThrows(ErrsException.Validation.class,
                () -> zips.create("X".repeat(21), "c", "s", "n"));
        assertThrows(ErrsException.Validation.class,
                () -> zips.create("12345", "X".repeat(65), "s", "n"));
        assertThrows(ErrsException.Validation.class,
                () -> zips.create("12345", "c", "X".repeat(9), "n"));
        assertThrows(ErrsException.Validation.class,
                () -> zips.create("12345", "c", "s", "X".repeat(65)));
        // The update path gets the same guard; fixture cleans itself.
        String zip = "9" + String.format("%09d",
                System.nanoTime() % 1_000_000_000);
        long id = zips.create(zip, "QA City", "QA", "QA State");
        try {
            assertThrows(ErrsException.Validation.class,
                    () -> zips.update(id, "X".repeat(65), "QA",
                            "QA State"));
            assertThrows(ErrsException.Validation.class,
                    () -> zips.update(id, "QA City", "X".repeat(9),
                            "QA State"));
        } finally {
            zips.delete(id);
        }
        // Boundary: exactly the column widths are still accepted.
        long ok = zips.create("8" + String.format("%09d",
                        (System.nanoTime() + 1) % 1_000_000_000),
                "C".repeat(64), "S".repeat(8), "N".repeat(64));
        zips.delete(ok);
    }
}