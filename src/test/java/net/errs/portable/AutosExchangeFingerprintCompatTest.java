package net.errs.portable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.Test;

/** MariaDB side of the dialect pair (H2GridSqlCompatTest pins the H2
 *  side): MariaDB rejects positional ORDER BY ordinals beyond the
 *  select-list width ("Unknown column '2' in 'ORDER BY'") where H2
 *  absorbs them. The baseline fingerprint in AutosExchange used
 *  ORDER BY 1,2 on every table and died on errs_db_2's single-column
 *  marker tables (errs_test_environment, _mig_0018_wide_source) at the
 *  last step of the import-support wipe-import. Runs on the disposable
 *  MariaDB (TestEnv) — the only harness that sees the MariaDB parser. */
class AutosExchangeFingerprintCompatTest {

    @Test
    void fingerprintsSingleColumnTablesOnMariaDb() throws Exception {
        try (var c = TestEnv.dataSource().getConnection()) {
            var fp = AutosExchange.fingerprints(c);
            assertTrue(fp.containsKey("errs_test_environment"),
                    "the single-column marker table must fingerprint");
            assertTrue(fp.containsKey("_mig_0018_wide_source"),
                    "the 0018 marker table must fingerprint");
            assertEquals(64, fp.get("errs_test_environment").length(),
                    "SHA-256 hex digest");
        }
    }
}
