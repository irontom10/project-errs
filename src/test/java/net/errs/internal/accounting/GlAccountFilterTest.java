package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** The GL list's account filter was accepted and ignored (both
 *  callers passed null, no route exposed it). It now restricts to
 *  entries with at least one line on the account, and the API
 *  exposes ?accountId=. */
@SpringBootTest
@ActiveProfiles("dev")
class GlAccountFilterTest {

    @Autowired
    AccountingService accounting;
    @Autowired
    DataSource ds;

    @Test
    void accountFilterRestrictsEntriesToTouchingOnes() throws Exception {
        long accountId;
        String code;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT l.ledger_account_id, a.account_code"
                     + " FROM journal_lines l"
                     + " JOIN ledger_accounts a ON a.ledger_account_id"
                     + " = l.ledger_account_id"
                     + " WHERE l.ledger_account_id IS NOT NULL"
                     + " GROUP BY l.ledger_account_id, a.account_code"
                     + " ORDER BY COUNT(*) DESC LIMIT 1");
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), "journal lines exist");
            accountId = rs.getLong(1);
            code = rs.getString(2);
        }

        var all = accounting.glEntries("", "", null);
        var filtered = accounting.glEntries("", "", accountId);
        assertFalse(filtered.isEmpty(), "the account has posted lines");
        assertTrue(filtered.size() <= all.size());
        for (Map<String, Object> row : filtered) {
            var detail = accounting.glEntry((Long) row.get("id"));
            boolean touches = ((List<?>) detail.get("lines")).stream()
                    .anyMatch(l -> code.equals(
                            ((Map<?, ?>) l).get("code")));
            assertTrue(touches,
                    "entry " + row.get("id") + " must touch " + code);
        }
    }
}