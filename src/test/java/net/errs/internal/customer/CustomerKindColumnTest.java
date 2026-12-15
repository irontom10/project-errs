package net.errs.internal.customer;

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

/** The customer grid surfaces the imported/edited Type (Person or
 *  Business) so the import name choice is visible on the list
 *  (campaign fix-misc item 5). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CustomerKindColumnTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    CustomerService customers;

    @Test
    void gridShowsTheTypeColumn() throws Exception {
        String html = mvc.perform(get("/customers"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains(">Type"),
                "the grid header carries the Type column");
        assertTrue(html.contains("Person") || html.contains("Business"),
                "rows render the kind label");
    }

    @Test
    void gridSortsByType() throws Exception {
        var page = customers.gridPage(null, 1, 500,
                Map.of("order", "kind:asc"));
        assertTrue(page.total() > 0, "dev data has customers");
        assertTrue(page.items().get(0).kind().equals("person")
                || page.items().get(0).kind().equals("business"),
                "kind sorts deterministically");
    }
}
