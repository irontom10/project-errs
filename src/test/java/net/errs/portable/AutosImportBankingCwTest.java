package net.errs.portable;

import com.healthmarketscience.jackcess.ColumnBuilder;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableBuilder;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Banking CW* family import proof (fx-import-banking-cw-family):
 *  tblCWTypeofAccount lands in bank_account_types (F10 case-folded
 *  seen-set — the live MDB repeats all 12 values), tblCWBankAccounts
 *  lands in bank_accounts (DOUBLE Starting Check Number -> BIGINT,
 *  SHORT_DATE_TIME statement date, MONEY balance via fitWidth) and
 *  tblCWPayees lands in check_payees. The scope-decision tables
 *  (tblCWCheckWriter / tblCWFirstTime / tblCWPreferences /
 *  tblCashDraw) stay in source — check_transactions /
 *  check_writer_prefs / cash_drawer_days land nothing. Runs the real
 *  importer (AutosExchange.importSnapshot) against a fresh portable
 *  store — the CLI path — like AutosImportLaborTypesTest. */
class AutosImportBankingCwTest {

    @TempDir
    Path dir;

    private Table table(Database db, String name, String... fields)
            throws IOException {
        var b = new TableBuilder(name);
        for (String f : fields) {
            String[] pair = f.split(":");
            b.addColumn(new ColumnBuilder(pair[0],
                    pair.length == 1 ? DataType.TEXT
                            : DataType.valueOf(pair[1])));
        }
        return b.toTable(db);
    }

    private static BigDecimal m(String v) {
        return new BigDecimal(v);
    }

    /** The 12 unique live tblCWTypeofAccount values (snap20 carries
     *  each of them twice — 24 rows). */
    private static final String[] TYPES = {
            "Beginning Balance", "Check", "Deposit", "Service Charge",
            "Interest", "ATM", "Returned Check", "Wire Transfer",
            "Withdrawal", "Other Fees", "Other Income", "Error Correction"};

    @Test
    void bankingCwFamilyImports() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            // The three required tables; one customer so the generic
            // loop has a row.
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName")
                    .addRow(43, "Alpha");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");

            // Type master: the 12 live values, then the snap20 repeat
            // shape (exact repeats + one case variant — uq_bank_account_
            // type is utf8mb4_unicode_ci, the F10 seen-set must fold
            // both) and a blank row (NOT NULL, stays in source).
            var types = table(db, "tblCWTypeofAccount", "Type of Account");
            for (String v : TYPES) types.addRow(v);
            types.addRow("Beginning Balance");
            types.addRow("Check");
            types.addRow("interest");
            types.addRow("   ");

            // Accounts: the two live snap20 rows (09895-07644 with the
            // DOUBLE starting check number + statement anchor; 549
            // with the full check-print identity), then a case-variant
            // account-number repeat (uq_bank_account_number is
            // unicode_ci), a blank bank name (NOT NULL) and a blank
            // account number (NOT NULL) — both stay in source.
            var accounts = table(db, "tblCWBankAccounts",
                    "Bank Account Number", "Type", "Bank Name",
                    "ABA Number", "Street", "Suite", "City",
                    "State/Province", "Zip/Postal Code", "Country",
                    "Contact Name", "Phone Number", "Fax Number",
                    "Starting Check Number:DOUBLE",
                    "Last Bank Statement Date:SHORT_DATE_TIME",
                    "Last Bank Statement Balance:MONEY");
            accounts.addRow("09895-07644", "Checking", "Flint", null,
                    null, null, "Albany", "Ga", null, null, null, null,
                    null, 2082.0, LocalDateTime.of(2000, 3, 5, 0, 0),
                    m("1183.24"));
            accounts.addRow("549", "CHECKING", "FLINT", "77878", "123",
                    null, "ALBANY", "GA", "31721", "USA", "ME",
                    "2298885307", null, 1.0, null, m("0.00"));
            accounts.addRow("acct-b", "Savings", "Beta Bank", null, null,
                    null, null, null, null, null, null, null, null,
                    null, null, null);
            accounts.addRow("ACCT-B", "Savings", "Beta Bank", null, null,
                    null, null, null, null, null, null, null, null,
                    null, null, null);
            accounts.addRow("NO-BANK", "Checking", "   ", null, null,
                    null, null, null, null, null, null, null, null,
                    null, null, null);
            accounts.addRow("   ", "Checking", "No Number", null, null,
                    null, null, null, null, null, null, null, null,
                    null, null, null);

            // Payees: the two live rows + an exact repeat + a case
            // variant (uq_check_payee is unicode_ci) + a blank row.
            var payees = table(db, "tblCWPayees", "Payees");
            payees.addRow("Carquest");
            payees.addRow("Transpower");
            payees.addRow("Carquest");
            payees.addRow("carquest");
            payees.addRow("   ");

            // Scope-decision tables: present in the fixture, must stay
            // in source (the check-writer/first-time/preference call
            // is Jesse's — the import must not fill them).
            var cw = table(db, "tblCWCheckWriter",
                    "Trans ID:LONG", "Trans Type", "Account Number",
                    "Check Number:INT", "Check Date:SHORT_DATE_TIME",
                    "Payee", "Payment Amount:MONEY",
                    "Deposit Amount:MONEY", "Memo", "Cleared:BOOLEAN",
                    "Void:BOOLEAN", "Print:BOOLEAN", "Voucher");
            cw.addRow(1L, "Service Charge", "09895-07644", 1, null,
                    "Falcon Cable", m("50.00"), m("0.00"), null,
                    false, false, false, null);
            cw.addRow(2L, "Returned Check", "09895-07644", 0,
                    LocalDateTime.of(2001, 11, 1, 0, 0), "   ",
                    m("0.00"), m("0.00"), null, false, false, false,
                    null);
            var firstTime = table(db, "tblCWFirstTime",
                    "First Time:BOOLEAN");
            firstTime.addRow(true);
            firstTime.addRow(true);
            var prefs = table(db, "tblCWPreferences", "Company Name",
                    "Street", "Suite", "City State Zip Code",
                    "Phone Number", "Default Bank Account Number");
            prefs.addRow("Emergency Road&Repair Service",
                    "2726 Lonesome Rd.", null, "Albany, Ga. 31721",
                    "(229) 888-5307", "123456789");
            table(db, "tblCashDraw",
                    "CashDate:SHORT_DATE_TIME", "Amount:MONEY");
        }

        // The CLI import path: initialize + migrations, then import
        // for the seeded shop 1.
        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // ---- bank_account_types: 12 unique land, repeats fold ----
            assertEquals(12L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM bank_account_types"
                    + " WHERE shop_id = 1", rs -> rs.getLong(1)),
                    "the snap20 repeat shape (12 values x2) collapses"
                    + " to the 12 unique types");
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM bank_account_types"
                    + " WHERE shop_id = 1 AND type_name ="
                    + " 'Beginning Balance'", rs -> rs.getLong(1)),
                    "the exact repeat lands once");
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM bank_account_types"
                    + " WHERE shop_id = 1 AND LOWER(type_name) ="
                    + " 'interest'", rs -> rs.getLong(1)),
                    "the case variant folds into 'Interest'");

            // ---- bank_accounts: rows land with the conversions ----
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM bank_accounts"
                    + " WHERE shop_id = 1", rs -> rs.getLong(1)),
                    "blank bank name / blank account number stay in"
                    + " source; the case-variant repeat folds");
            var a1 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT account_type, bank_name, city,"
                    + " state_province, starting_check_number,"
                    + " last_statement_date, last_statement_balance"
                    + " FROM bank_accounts"
                    + " WHERE shop_id = 1 AND account_number ="
                    + " '09895-07644'",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getLong(5), rs.getDate(6),
                            rs.getBigDecimal(7)});
            assertEquals("Checking", a1[0]);
            assertEquals("Flint", a1[1]);
            assertEquals("Albany", a1[2]);
            assertEquals("Ga", a1[3]);
            assertEquals(2082L, (Long) a1[4],
                    "DOUBLE Starting Check Number -> BIGINT");
            assertEquals(java.sql.Date.valueOf("2000-03-05"), a1[5],
                    "statement date carries its DATE part");
            assertEquals(0, ((BigDecimal) a1[6]).compareTo(m("1183.24")),
                    "MONEY balance -> DECIMAL(19,2)");
            var a2 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT aba_number, zip_postal_code, country,"
                    + " contact_name, phone_number, starting_check_number,"
                    + " last_statement_date, last_statement_balance"
                    + " FROM bank_accounts"
                    + " WHERE shop_id = 1 AND account_number = '549'",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getLong(6), rs.getDate(7),
                            rs.getBigDecimal(8)});
            assertEquals("77878", a2[0]);
            assertEquals("31721", a2[1]);
            assertEquals("USA", a2[2]);
            assertEquals("ME", a2[3]);
            assertEquals("2298885307", a2[4]);
            assertEquals(1L, (Long) a2[5]);
            assertNull(a2[6], "null statement date stays null");
            assertEquals(0, ((BigDecimal) a2[7]).compareTo(BigDecimal.ZERO));
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM bank_accounts"
                    + " WHERE shop_id = 1 AND account_number ="
                    + " 'acct-b'", rs -> rs.getLong(1)),
                    "the case-variant account number lands once");
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM bank_accounts"
                    + " WHERE shop_id = 1 AND account_number ="
                    + " 'NO-BANK'", rs -> rs.getLong(1)),
                    "the blank bank name stays in source");

            // ---- check_payees: the two live payees, repeats fold ----
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM check_payees"
                    + " WHERE shop_id = 1", rs -> rs.getLong(1)),
                    "exact repeat + case variant + blank stay out");
            assertEquals("Carquest", net.errs.engine.EngineDb.querySingle(
                    c, "SELECT MIN(payee_name) FROM check_payees"
                    + " WHERE shop_id = 1", rs -> rs.getString(1)));
            assertEquals("Transpower", net.errs.engine.EngineDb.querySingle(
                    c, "SELECT MAX(payee_name) FROM check_payees"
                    + " WHERE shop_id = 1", rs -> rs.getString(1)));

            // ---- scope decision: the check-writer family stays out ----
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM check_transactions",
                    rs -> rs.getLong(1)),
                    "tblCWCheckWriter is a scope decision (RECOMMENDATION)");
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM check_writer_prefs",
                    rs -> rs.getLong(1)),
                    "tblCWPreferences is a scope decision"
                    + " (RECOMMENDATION)");
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM cash_drawer_days",
                    rs -> rs.getLong(1)),
                    "tblCashDraw carries 0 rows (nothing to fill)");

            // ---- no external_record_links (BankingService owns the
            // maintenance surfaces and their ids — the pay_types /
            // part_groups / labor_track_types precedent) ----
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE external_table IN ('tblCWBankAccounts',"
                    + " 'tblCWTypeofAccount', 'tblCWPayees')",
                    rs -> rs.getLong(1)));
        }
    }
}
