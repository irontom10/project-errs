package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.PreparedStatement;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** LIKE metacharacters in search terms match literally: a user
 *  typing % or _ used to get wildcard semantics (search "10%Y"
 *  matched 10YA and 10xY as well as the literal 10%Y part). */
@SpringBootTest
@ActiveProfiles("dev")
class PartSearchWildcardTest {

    @Autowired
    PartService parts;
    @Autowired
    DataSource ds;

    private void part(String number, String description) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description)"
                     + " VALUES (?, ?)")) {
            ps.setString(1, number);
            ps.setString(2, description);
            ps.executeUpdate();
        }
    }

    @Test
    void wildcardCharactersMatchLiterally() throws Exception {
        String run = String.valueOf(System.nanoTime());
        part("XW1-" + run, "oil 10%Y filter");
        part("XW2-" + run, "oil 10YA filter");
        part("XW3-" + run, "oil 10xY filter");

        PartService.Page<PartService.PartRow> list =
                parts.list("10%Y", 1, 25);
        assertEquals(1, list.items().size(),
                "the catalog list must match the literal term only");
        assertEquals("oil 10%Y filter", list.items().get(0).description());

        PartService.Page<PartService.SearchRow> search =
                parts.searchPage(java.util.Map.of("q", "10%Y"),
                        false, 1, 25);
        assertEquals(1, search.items().size(),
                "the search form must match the literal term only");
    }
}