package net.errs.internal.banking;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.internal.system.ShopPreferences;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Service;

/** Shop-scoped banking / cash-drawer / check-writer service (round-8
 *  wave C). Legacy anchors (~/git/autos2000 kb):
 *  <ul>
 *  <li>frmBankAccounts / frmBankSearchDialog / frmBankPrintDialog over
 *      tblCWBankAccounts + tblCWTypeofAccount (kb/03-db-schema-raw.sql:
 *      280-299,337; corpus 9024-9240).</li>
 *  <li>frmCheckWriter + zCheck Register (frmCheckRegister) +
 *      frmCheckSearchDialog + frmCheckPrintDialog + frmCWStubDetail over
 *      tblCWCheckWriter / tblCWStub / tblCWPayees / tblCWPreferences
 *      (raw schema 300-336; corpus 11185-11830, 15026-15040). The
 *      legacy register is an INDEPENDENT manual ledger — no WO/AR/AP
 *      posting ever linked to tblCWCheckWriter (kb/08 §8.2 [V]) — so
 *      ERRS posts no journal rows from it; the engine journal stays the
 *      only money path.</li>
 *  <li>frmCheckReconciliation + frmCheckRecRegister: Checkbook Balance
 *      = DSum("0+[Deposit Amount]-[Payment Amount]") per account, Void
 *      &lt;&gt; True; uncleared totals/counts keep the LEGACY asymmetry
 *      (checks exclude Void, deposits do not — corpus 11421 vs
 *      11430/11440); Balance Difference = Checkbook − Bank, UnCleared
 *      Amount = Uncleared Deposits − Uncleared Checks, Unresolved
 *      Difference = Difference − UnCleared Amount (corpus 11311-11380).</li>
 *  <li>frmDeposit: deposits consolidate customer receipts; the engine
 *      already posted those receipts at receipt time, so deposit_links
 *      is traceability only (migration 0022 header).</li>
 *  <li>frmCashBegin / frmCashDate / frmCashDrawToday / frmCashDrawEdit
 *      (+Sub) over tblCashDraw (raw schema 189-192; corpus 10786-11002):
 *      per-day Opening Amount; the runtime tblTempCashDrawTotals
 *      (BeginBalance/Checks/Cash + "Day Ending Cash Draw Balance",
 *      corpus 11001/39876-39915) is computed here from cash_drawer_days
 *      + customer_payments tender rows — no temp tables.</li>
 *  <li>frmPRPayType / frmPRTypeQuickList / frmPRPayTypeNotInList over
 *      tblPRPayType (raw schema 858+; corpus 26798-26930,
 *      27019-27031, 77782-77785).</li>
 *  </ul>
 *  The legacy "Use Cash Draw" preference (cboUseCash, corpus 20690-20698)
 *  maps to shop_preferences key {@value #USE_CASH_DRAW_KEY}; unset means
 *  enabled (legacy default is unrecoverable from the corpus — reported,
 *  not invented). Physical drawer hardware is EXTERNAL-BLOCKED; the
 *  browser cash-session accounting is implemented in full. */
@Service
public class BankingService {

    /** Legacy cboUseCash "Use Cash Draw" preference key. */
    public static final String USE_CASH_DRAW_KEY = "useCashDraw";

    /** Legacy tblCWCheckWriter Trans Type domain (corpus 11541-11546 +
     *  kb/08 §8.2: Check / Service Charge / Returned Check / Deposit). */
    /** tblCWPreferences upsert (one row per shop; uq_check_writer_
     *  prefs). ON DUPLICATE KEY UPDATE ... VALUES() is the shared
     *  upsert idiom — H2 MODE=MySQL compat tested. */
    public static final String WRITER_PREFS_UPSERT_SQL =
            "INSERT INTO check_writer_prefs"
            + " (shop_id, company_name, street, suite,"
            + " city_state_zip, phone_number,"
            + " default_bank_account_number) VALUES (?, ?, ?,"
            + " ?, ?, ?, ?) ON DUPLICATE KEY UPDATE company_name ="
            + " VALUES(company_name), street = VALUES(street),"
            + " suite = VALUES(suite), city_state_zip ="
            + " VALUES(city_state_zip), phone_number ="
            + " VALUES(phone_number), default_bank_account_number ="
            + " VALUES(default_bank_account_number)";

    /** frmDeposit unlinked-receipt list (TRIM/CONCAT customer label +
     *  LEFT JOIN ... IS NULL anti-join; H2 compat tested). */
    public static final String UNLINKED_RECEIPTS_SQL =
            "SELECT p.customer_payment_id, p.customer_id,"
            + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
            + " COALESCE(c.first_name, ''), ' ',"
            + " COALESCE(c.last_name, ''))) AS customer,"
            + " p.payment_method, p.amount, p.received_at,"
            + " COALESCE(p.reference, '') AS reference"
            + " FROM customer_payments p"
            + " JOIN customers c ON c.customer_id = p.customer_id"
            + " LEFT JOIN deposit_links l ON l.shop_id = p.shop_id"
            + " AND l.customer_payment_id = p.customer_payment_id"
            + " WHERE p.shop_id = ? AND p.payment_kind = 'receipt'"
            + " AND l.link_id IS NULL"
            + " ORDER BY p.received_at, p.customer_payment_id";

    /** rptCashDraw tender sums over the engine's receipt rows:
     *  payment_method CHECK = Checks, everything else = Cash. */
    public static final String DRAWER_TENDER_CHECKS_SQL =
            "SELECT COALESCE(SUM(amount), 0) FROM"
            + " customer_payments WHERE shop_id = ? AND"
            + " payment_kind = 'receipt' AND payment_method ="
            + " 'CHECK' AND received_at >= ? AND received_at < ?";
    public static final String DRAWER_TENDER_CASH_SQL =
            "SELECT COALESCE(SUM(amount), 0) FROM"
            + " customer_payments WHERE shop_id = ? AND"
            + " payment_kind = 'receipt' AND payment_method <>'CHECK'"
            + " AND received_at >= ? AND received_at < ?";

    public static final List<String> TRANS_TYPES =
            List.of("Check", "Deposit", "Service Charge", "Returned Check");

    /** Legacy frmCheckSearchDialog "Type of Search" domain (corpus
     *  11494-11535). */
    public static final List<String> SEARCH_TYPES = List.of(
            "checkNumber", "payee", "depositDate",
            "adjustmentType", "memoKeyword");

    /** Legacy frmBankSearchDialog "Type of Search" domain (corpus
     *  9207-9240). */
    public static final List<String> BANK_SEARCH_TYPES = List.of(
            "accountType", "accountNumber", "bankName");

    /** Legacy frmBankPrintDialog "Type of Print" domain (corpus
     *  9159-9206). */
    public static final List<String> BANK_PRINT_MODES = List.of(
            "current", "range", "all");

    /** Bank account master row (tblCWBankAccounts shape). */
    public record BankAccount(long bankAccountId, String accountNumber,
            String accountType, String bankName, String abaNumber,
            String street, String suite, String city, String stateProvince,
            String zipPostalCode, String country, String contactName,
            String phoneNumber, String faxNumber, Long startingCheckNumber,
            LocalDate lastStatementDate, BigDecimal lastStatementBalance) {
    }

    /** Check-register transaction row (tblCWCheckWriter shape). */
    public record CheckTransaction(long transId, long bankAccountId,
            String transType, long checkNumber, LocalDate checkDate,
            String payee, BigDecimal paymentAmount, BigDecimal depositAmount,
            String memo, String voucher, boolean cleared, boolean voided,
            boolean printed) {
    }

    /** Register row + the legacy running Balance (Field20 DSum over
     *  non-void rows up to and including this Trans ID, per account). */
    public record RegisterRow(CheckTransaction transaction,
            BigDecimal balance) {
    }

    /** Reconciliation summary (frmCheckReconciliation control map). */
    public record Recon(long bankAccountId, String bankName,
            BigDecimal bankBalance, BigDecimal checkbookBalance,
            BigDecimal unclearedChecks, BigDecimal unclearedDeposits,
            long countUnclearedChecks, long countUnclearedDeposits,
            BigDecimal balanceDifference, BigDecimal unClearedAmount,
            BigDecimal unresolvedDifference, LocalDate lastStatementDate,
            BigDecimal lastStatementBalance) {
    }

    /** Cash-drawer day (tblCashDraw: CashDate + Amount). */
    public record DrawerDay(LocalDate cashDate,
            BigDecimal beginningBalance) {
    }

    /** Cash Drawer Reconciliation (rptCashDraw: BeginBalance + Checks +
     *  Cash = "Day Ending Cash Draw Balance"). */
    public record DrawerTotals(LocalDate cashDate, BigDecimal beginBalance,
            BigDecimal checks, BigDecimal cash, BigDecimal ending,
            boolean dayMaintained) {
    }

    /** Payroll pay type (tblPRPayType shape). */
    public record PayType(long payTypeId, String payDesc, String shortName,
            Long frequency, Double hoursPerUnit, Integer sysPayType,
            Integer w2BoxCode, boolean otEnabled, Double otQuantity,
            Double otRate, Long otPayTypeId, Long defaultExpAcct) {
    }

    private final DataSource ds;
    private final long shopId;
    private final EngineDb db;

    public BankingService(DataSource ds, ShopContext shop) {
        this.ds = ds;
        this.shopId = shop.shopId();
        this.db = new EngineDb(ds);
    }

    public long shopId() {
        return shopId;
    }

    // ------------------------------------------------------------------
    // Bank accounts (frmBankAccounts)
    // ------------------------------------------------------------------

    /** frmBankSearchDialog: By Account Type / By Bank Account Number /
     *  By Bank Name; blank search text lists everything. */
    public List<BankAccount> bankAccounts(String searchType,
            String searchText) {
        String type = Boundary.text(searchType);
        String text = Boundary.text(searchText);
        StringBuilder sql = new StringBuilder(
                "SELECT bank_account_id, account_number, account_type,"
                + " bank_name, aba_number, street, suite, city,"
                + " state_province, zip_postal_code, country, contact_name,"
                + " phone_number, fax_number, starting_check_number,"
                + " last_statement_date, last_statement_balance"
                + " FROM bank_accounts WHERE shop_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        if (text != null) {
            if ("accountType".equals(type)) {
                sql.append(" AND account_type = ?");
                args.add(text);
            } else if ("accountNumber".equals(type)) {
                sql.append(" AND account_number = ?");
                args.add(text);
            } else if ("bankName".equals(type)) {
                sql.append(" AND bank_name LIKE ?");
                args.add("%" + text + "%");
            } else {
                throw new ErrsException.Validation(
                        "unknown bank search type: " + type);
            }
        }
        sql.append(" ORDER BY bank_name, account_number");
        return query(sql.toString(), args, BankingService::mapAccount);
    }

    public BankAccount bankAccount(long bankAccountId) {
        BankAccount account = querySingle(
                "SELECT bank_account_id, account_number, account_type,"
                + " bank_name, aba_number, street, suite, city,"
                + " state_province, zip_postal_code, country, contact_name,"
                + " phone_number, fax_number, starting_check_number,"
                + " last_statement_date, last_statement_balance"
                + " FROM bank_accounts WHERE shop_id = ?"
                + " AND bank_account_id = ?",
                List.of(shopId, bankAccountId),
                BankingService::mapAccount);
        if (account == null) {
            throw new ErrsException.NotFound("bank account " + bankAccountId);
        }
        return account;
    }

    /** frmBankAccounts Save (cmdNew/boxAdd + Detail fields). Duplicate
     *  account number per shop is a Duplicate (uq_bank_account_number).
     *  QA F4: the VARCHAR(50) columns (0022) carry the same service-side
     *  caps as the address fields — over-width input is a labelled
     *  Validation (400), never the MySQL 1406 / H2 strict-VARCHAR
     *  Invariant 500 (the OC-notes lane's shape, banking half). */
    public long saveBankAccount(Map<String, String> form, Long id) {
        String accountNumber = trimText(Boundary.requiredText(
                form.get("accountNumber"), "bank account number"),
                50, "bank account number");
        String bankName = trimText(Boundary.requiredText(
                form.get("bankName"), "bank name"), 50, "bank name");
        String accountType = Boundary.text(form.get("accountType"));
        if (accountType != null && accountType.length() > 50) {
            throw new ErrsException.Validation("account type is too long");
        }
        Map<String, String> values = new LinkedHashMap<>();
        values.put("account_number", accountNumber);
        values.put("account_type", accountType == null ? "" : accountType);
        values.put("bank_name", bankName);
        values.put("aba_number", trim50(form.get("abaNumber"), "ABA number"));
        values.put("street", trim50(form.get("street"), "street"));
        values.put("suite", trim50(form.get("suite"), "suite"));
        values.put("city", trim50(form.get("city"), "city"));
        values.put("state_province",
                trim50(form.get("stateProvince"), "state/province"));
        values.put("zip_postal_code",
                trim50(form.get("zipPostalCode"), "zip/postal code"));
        values.put("country", trim50(form.get("country"), "country"));
        values.put("contact_name",
                trim50(form.get("contactName"), "contact name"));
        values.put("phone_number",
                trim50(form.get("phoneNumber"), "phone number"));
        values.put("fax_number", trim50(form.get("faxNumber"), "fax number"));
        Long starting = Boundary.idOrNull(form.get("startingCheckNumber"),
                "starting check number");
        LocalDate statementDate = Boundary.date(form.get("lastStatementDate"),
                "last statement date");
        BigDecimal parsedBalance = Boundary.moneyOrNull(
                form.get("lastStatementBalance"), "last statement balance");
        final BigDecimal statementBalance = parsedBalance == null ? null
                : Money.fitWidth(parsedBalance, 19, 2,
                        "last statement balance");
        return db.inTx(conn -> {
            List<Object> dupArgs = new ArrayList<>(
                    List.of(shopId, accountNumber));
            if (id != null) {
                dupArgs.add(id);
            }
            Long dup = EngineDb.querySingle(conn,
                    "SELECT bank_account_id FROM bank_accounts WHERE"
                    + " shop_id = ? AND account_number = ?"
                    + (id == null ? "" : " AND bank_account_id <> ?"),
                    rs -> rs.getLong(1), dupArgs.toArray());
            if (dup != null) {
                throw new ErrsException.Duplicate(
                        "bank account number already exists: "
                        + accountNumber);
            }
            if (id == null) {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO bank_accounts (shop_id, account_number,"
                        + " account_type, bank_name, aba_number, street,"
                        + " suite, city, state_province, zip_postal_code,"
                        + " country, contact_name, phone_number, fax_number,"
                        + " starting_check_number, last_statement_date,"
                        + " last_statement_balance) VALUES (?, ?, ?, ?, ?,"
                        + " ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        shopId, accountNumber,
                        emptyToNull(accountType), bankName,
                        emptyToNull(values.get("aba_number")),
                        emptyToNull(values.get("street")), emptyToNull(values.get("suite")),
                        emptyToNull(values.get("city")),
                        emptyToNull(values.get("state_province")),
                        emptyToNull(values.get("zip_postal_code")),
                        emptyToNull(values.get("country")),
                        emptyToNull(values.get("contact_name")),
                        emptyToNull(values.get("phone_number")),
                        emptyToNull(values.get("fax_number")), starting,
                        statementDate, statementBalance);
            }
            bankAccount(id);
            EngineDb.exec(conn,
                    "UPDATE bank_accounts SET account_number = ?,"
                    + " account_type = ?, bank_name = ?, aba_number = ?,"
                    + " street = ?, suite = ?, city = ?, state_province = ?,"
                    + " zip_postal_code = ?, country = ?, contact_name = ?,"
                    + " phone_number = ?, fax_number = ?,"
                    + " starting_check_number = ?, last_statement_date = ?,"
                    + " last_statement_balance = ? WHERE shop_id = ?"
                    + " AND bank_account_id = ?",
                    accountNumber, emptyToNull(accountType), bankName,
                    emptyToNull(values.get("aba_number")),
                    emptyToNull(values.get("street")), emptyToNull(values.get("suite")),
                    emptyToNull(values.get("city")),
                    emptyToNull(values.get("state_province")),
                    emptyToNull(values.get("zip_postal_code")),
                    emptyToNull(values.get("country")),
                    emptyToNull(values.get("contact_name")),
                    emptyToNull(values.get("phone_number")),
                    emptyToNull(values.get("fax_number")), starting,
                    statementDate, statementBalance, shopId, id);
            return id;
        });
    }

    /** Delete guard: transactions keep the account's history (legacy
     *  register rows carry the account number; a delete would orphan
     *  them — State, not cascade). */
    public void deleteBankAccount(long bankAccountId) {
        db.inTx(conn -> {
            bankAccountRow(conn, bankAccountId);
            Long used = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM check_transactions WHERE"
                    + " shop_id = ? AND bank_account_id = ?",
                    rs -> rs.getLong(1), shopId, bankAccountId);
            if (used != null && used > 0) {
                throw new ErrsException.State(
                        "bank account has " + used
                        + " register transactions — delete them first");
            }
            EngineDb.exec(conn, "DELETE FROM bank_accounts WHERE shop_id = ?"
                    + " AND bank_account_id = ?", shopId, bankAccountId);
            return null;
        });
    }

    // ------------------------------------------------------------------
    // Account types (tblCWTypeofAccount)
    // ------------------------------------------------------------------

    public List<String> bankAccountTypes() {
        return query("SELECT type_name FROM bank_account_types"
                + " WHERE shop_id = ? ORDER BY type_name",
                List.of(shopId), rs -> rs.getString(1));
    }

    /** tblCWTypeofAccount maintenance (the Type combo source, corpus
     *  11546/11565). Duplicate type is a Duplicate. */
    public String saveBankAccountType(String name) {
        String type = Boundary.requiredText(name, "account type");
        if (type.length() > 50) {
            throw new ErrsException.Validation("account type is too long");
        }
        db.inTx(conn -> {
            Long dup = EngineDb.querySingle(conn,
                    "SELECT type_id FROM bank_account_types WHERE shop_id"
                    + " = ? AND type_name = ?", rs -> rs.getLong(1),
                    shopId, type);
            if (dup != null) {
                throw new ErrsException.Duplicate(
                        "account type already exists: " + type);
            }
            EngineDb.exec(conn, "INSERT INTO bank_account_types (shop_id,"
                    + " type_name) VALUES (?, ?)", shopId, type);
            return null;
        });
        return type;
    }

    public void deleteBankAccountType(String name) {
        db.inTx(conn -> {
            Long used = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM bank_accounts WHERE shop_id = ?"
                    + " AND account_type = ?", rs -> rs.getLong(1),
                    shopId, name);
            if (used != null && used > 0) {
                throw new ErrsException.State(name + " is used by " + used
                        + " bank account(s)");
            }
            EngineDb.exec(conn, "DELETE FROM bank_account_types WHERE"
                    + " shop_id = ? AND type_name = ?", shopId, name);
            return null;
        });
    }

    // ------------------------------------------------------------------
    // Check register (frmCheckWriter + zCheck Register)
    // ------------------------------------------------------------------

    /** Register listing for one account. view=uncleared filters
     *  Cleared=0 (legacy Uncleared Only toggle, corpus 11358-11364);
     *  search applies the frmCheckSearchDialog "Type of Search"
     *  domain. Rows come back in legacy register order (date, trans)
     *  with the running Balance computed exactly as the legacy Field20
     *  DSum: non-void rows, per account, deposits minus payments,
     *  cumulative up to each row. */
    public List<RegisterRow> register(long bankAccountId, String view,
            String searchType, String searchText) {
        bankAccount(bankAccountId);
        String text = Boundary.text(searchText);
        String type = Boundary.text(searchType);
        StringBuilder sql = new StringBuilder(
                "SELECT trans_id, bank_account_id, trans_type,"
                + " check_number, check_date, payee, payment_amount,"
                + " deposit_amount, memo, voucher, cleared, voided,"
                + " printed FROM check_transactions WHERE shop_id = ?"
                + " AND bank_account_id = ?");
        List<Object> args = new ArrayList<>(
                List.of(shopId, bankAccountId));
        if ("uncleared".equals(Boundary.text(view))) {
            sql.append(" AND cleared = FALSE");
        }
        if (text != null) {
            if ("checkNumber".equals(type)) {
                long number = parseLong(text, "check number");
                sql.append(" AND check_number = ?");
                args.add(number);
            } else if ("payee".equals(type)) {
                sql.append(" AND payee LIKE ?");
                args.add("%" + text + "%");
            } else if ("depositDate".equals(type)) {
                sql.append(" AND check_date = ?");
                args.add(Boundary.date(text, "deposit date"));
            } else if ("adjustmentType".equals(type)) {
                if (!TRANS_TYPES.contains(text)) {
                    throw new ErrsException.Validation(
                            "unknown transaction type: " + text);
                }
                sql.append(" AND trans_type = ?");
                args.add(text);
            } else if ("memoKeyword".equals(type)) {
                sql.append(" AND memo LIKE ?");
                args.add("%" + text + "%");
            } else {
                throw new ErrsException.Validation(
                        "unknown search type: " + type);
            }
        }
        sql.append(" ORDER BY check_date, trans_id");
        List<CheckTransaction> rows = query(sql.toString(), args,
                BankingService::mapTransaction);
        BigDecimal balance = BigDecimal.ZERO;
        List<RegisterRow> out = new ArrayList<>(rows.size());
        for (CheckTransaction t : rows) {
            if (!t.voided()) {
                balance = balance.add(t.depositAmount())
                        .subtract(t.paymentAmount());
            }
            out.add(new RegisterRow(t, Money.round2(balance)));
        }
        return out;
    }

    /** Legacy CheckNum() (corpus 11653 "=CheckNum()" — the function
     *  body is NOT recoverable from the corpus). Documented ERRS
     *  semantics: max(starting check number, every used check number)
     *  + 1; a never-used account starts one past its Starting Check
     *  Number. Reported, not invented. */
    public long nextCheckNumber(long bankAccountId) {
        return db.inTx(conn -> {
            BankAccount account = bankAccountRow(conn, bankAccountId);
            Long max = EngineDb.querySingle(conn,
                    "SELECT COALESCE(MAX(check_number), 0)"
                    + " FROM check_transactions WHERE shop_id = ?"
                    + " AND bank_account_id = ?",
                    rs -> rs.getLong(1), shopId, bankAccountId);
            long base = account.startingCheckNumber() == null ? 0
                    : account.startingCheckNumber();
            return Math.max(base, max == null ? 0 : max) + 1;
        });
    }

    /** frmCheckWriter Transaction save (cmdNew/boxAdd). Check rows
     *  auto-number via CheckNum() unless an explicit number is given
     *  (unique per account among non-void rows); the payee is added to
     *  tblCWPayees' ERRS equivalent when new. Deposit rows carry the
     *  deposit amount; Service Charge / Returned Check carry the
     *  payment amount. */
    public long saveTransaction(Map<String, String> form) {
        long accountId = Boundary.id(form.get("bankAccountId"),
                "bank account");
        String transType = Boundary.requiredText(form.get("transType"),
                "transaction type");
        if (!TRANS_TYPES.contains(transType)) {
            throw new ErrsException.Validation(
                    "transaction type must be one of " + TRANS_TYPES);
        }
        LocalDate date = Boundary.date(form.get("checkDate"),
                "check date");
        if (date == null) {
            date = LocalDate.now(); // legacy Check Date =Date()
        }
        String payee = trim50(form.get("payee"), "payee");
        String memo = trimText(form.get("memo"), 150, "memo");
        String voucher = trimText(form.get("voucher"), 255, "voucher");
        BigDecimal payment = Boundary.moneyOrNull(form.get("paymentAmount"),
                "payment amount");
        BigDecimal deposit = Boundary.moneyOrNull(form.get("depositAmount"),
                "deposit amount");
        Long checkNumber = Boundary.idOrNull(form.get("checkNumber"),
                "check number");
        if (payment == null) {
            payment = BigDecimal.ZERO;
        }
        if (deposit == null) {
            deposit = BigDecimal.ZERO;
        }
        // QA F4: DECIMAL(19,2) integer-part overflow is a Validation,
        // never the database Invariant 500 (Money.fitWidth is the house
        // shape — the 0022 import block already uses it).
        payment = Money.fitWidth(payment, 19, 2, "payment amount");
        deposit = Money.fitWidth(deposit, 19, 2, "deposit amount");
        if ("Check".equals(transType)) {
            if (payee == null) {
                throw new ErrsException.Validation(
                        "payee required (Pay to the Order Of)");
            }
            if (payment.signum() <= 0) {
                throw new ErrsException.Validation(
                        "check payment amount must be > 0");
            }
        } else if ("Deposit".equals(transType)) {
            if (deposit.signum() <= 0) {
                throw new ErrsException.Validation(
                        "deposit amount must be > 0");
            }
        } else {
            if (payment.signum() <= 0) {
                throw new ErrsException.Validation(transType
                        + " amount must be > 0");
            }
        }
        if (checkNumber != null && checkNumber < 0) {
            throw new ErrsException.Validation(
                    "check number cannot be negative");
        }
        final LocalDate checkDate = date == null
                ? LocalDate.now() : date;
        final BigDecimal payAmount = payment;
        final BigDecimal depositAmount = deposit;
        final Long requestedNumber = checkNumber;
        return db.inTx(conn -> {
            bankAccountRow(conn, accountId);
            long resolvedNumber;
            if ("Check".equals(transType)) {
                if (requestedNumber == null) {
                    resolvedNumber = nextCheckNumberLocked(conn, accountId);
                } else {
                    Long dup = EngineDb.querySingle(conn,
                            "SELECT trans_id FROM check_transactions WHERE"
                            + " shop_id = ? AND bank_account_id = ?"
                            + " AND check_number = ? AND voided = FALSE"
                            + " AND trans_type = 'Check'",
                            rs -> rs.getLong(1), shopId, accountId,
                            requestedNumber);
                    if (dup != null) {
                        throw new ErrsException.Duplicate(
                                "check number already used: "
                                + requestedNumber);
                    }
                    resolvedNumber = requestedNumber;
                }
            } else {
                resolvedNumber = 0L;
            }
            if (payee != null) {
                rememberPayee(conn, payee);
            }
            return EngineDb.insertReturnKey(conn,
                    "INSERT INTO check_transactions (shop_id,"
                    + " bank_account_id, trans_type, check_number,"
                    + " check_date, payee, payment_amount, deposit_amount,"
                    + " memo, voucher) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?,"
                    + " ?)",
                    shopId, accountId, transType, resolvedNumber, checkDate,
                    emptyToNull(payee), payAmount, depositAmount,
                    emptyToNull(memo), emptyToNull(voucher));
        });
    }

    /** Void / unvoid (Payee Display "VOID-" prefix, corpus 11421). */
    public void setVoided(long transId, boolean voided) {
        transaction(transId);
        db.inTx(conn -> {
            EngineDb.exec(conn, "UPDATE check_transactions SET voided = ?"
                    + " WHERE shop_id = ? AND trans_id = ?",
                    voided, shopId, transId);
            return null;
        });
    }

    /** Cleared toggle (frmCheckRecRegister Cleared column / Clear
     *  Marks, corpus 11790-11820). */
    public void setCleared(long transId, boolean cleared) {
        transaction(transId);
        db.inTx(conn -> {
            EngineDb.exec(conn, "UPDATE check_transactions SET cleared = ?"
                    + " WHERE shop_id = ? AND trans_id = ?",
                    cleared, shopId, transId);
            return null;
        });
    }

    /** Print Marked Checks: mark a set of transactions printed. */
    public void markPrinted(List<Long> transIds) {
        if (transIds == null || transIds.isEmpty()) {
            throw new ErrsException.Validation(
                    "no transactions selected to mark printed");
        }
        db.inTx(conn -> {
            for (Long id : transIds) {
                transaction(conn, id);
                EngineDb.exec(conn, "UPDATE check_transactions SET"
                        + " printed = TRUE WHERE shop_id = ? AND trans_id"
                        + " = ?", shopId, id);
            }
            return null;
        });
    }

    public CheckTransaction transaction(long transId) {
        try (Connection conn = ds.getConnection()) {
            return transaction(conn, transId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("banking read failed", e);
        }
    }

    public List<CheckTransaction> transactions(long bankAccountId) {
        return register(bankAccountId, "all", null, null).stream()
                .map(RegisterRow::transaction).toList();
    }

    // ------------------------------------------------------------------
    // Stub lines (frmCWStubDetail over runtime tblCWStub)
    // ------------------------------------------------------------------

    public List<String> stubLines(long transId) {
        transaction(transId);
        return query("SELECT description FROM check_stub_lines WHERE"
                + " shop_id = ? AND trans_id = ? ORDER BY line_no",
                List.of(shopId, transId), rs -> rs.getString(1));
    }

    /** frmCWStubDetail "Update Information" (cmdClose/txtDescription
     *  over the legacy temp tblCWStub; ERRS persists per transaction,
     *  migration 0022 header). Empty lines clear the stub. */
    public void saveStubLines(long transId, List<String> descriptions) {
        transaction(transId);
        db.inTx(conn -> {
            EngineDb.exec(conn, "DELETE FROM check_stub_lines WHERE"
                    + " shop_id = ? AND trans_id = ?", shopId, transId);
            int line = 1;
            for (String description : descriptions) {
                String text = trimText(description, 255, "stub line");
                if (text == null) {
                    continue;
                }
                EngineDb.exec(conn, "INSERT INTO check_stub_lines"
                        + " (shop_id, trans_id, line_no, description)"
                        + " VALUES (?, ?, ?, ?)", shopId, transId, line++,
                        text);
            }
            return null;
        });
    }

    public List<String> payees() {
        return query("SELECT payee_name FROM check_payees WHERE shop_id = ?"
                + " ORDER BY payee_name", List.of(shopId),
                rs -> rs.getString(1));
    }

    // ------------------------------------------------------------------
    // Check-writer preferences / letterhead (tblCWPreferences)
    // ------------------------------------------------------------------

    public Map<String, Object> writerPrefs() {
        Map<String, Object> prefs = new LinkedHashMap<>();
        try (Connection conn = ds.getConnection()) {
            Map<String, Object> row = EngineDb.queryRow(conn,
                    "SELECT company_name, street, suite, city_state_zip,"
                    + " phone_number, default_bank_account_number FROM"
                    + " check_writer_prefs WHERE shop_id = ?", shopId);
            prefs.put("companyName", row == null || row.get("company_name")
                    == null ? "" : row.get("company_name"));
            prefs.put("street", row == null || row.get("street") == null
                    ? "" : row.get("street"));
            prefs.put("suite", row == null || row.get("suite") == null
                    ? "" : row.get("suite"));
            prefs.put("cityStateZip", row == null
                    || row.get("city_state_zip") == null
                    ? "" : row.get("city_state_zip"));
            prefs.put("phoneNumber", row == null
                    || row.get("phone_number") == null
                    ? "" : row.get("phone_number"));
            prefs.put("defaultBankAccountNumber", row == null
                    || row.get("default_bank_account_number") == null
                    ? "" : row.get("default_bank_account_number"));
            return prefs;
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "banking writer prefs read failed", e);
        }
    }

    /** tblCWPreferences maintenance (letterhead + Default Bank Account
     *  Number, corpus 11800 / kb/08 §8.2). Stored in the dedicated
     *  check_writer_prefs row (migration 0022, one row per shop). */
    public void saveWriterPrefs(Map<String, String> form) {
        String companyName = trim50(form.get("companyName"),
                "company name");
        String street = trim50(form.get("street"), "street");
        String suite = trim50(form.get("suite"), "suite");
        String cityStateZip = trimText(form.get("cityStateZip"), 50,
                "city/state/zip");
        String phoneNumber = trim50(form.get("phoneNumber"),
                "phone number");
        String defaultAccount = trim50(
                form.get("defaultBankAccountNumber"),
                "default bank account number");
        if (defaultAccount != null) {
            boolean known = bankAccounts(null, null).stream().anyMatch(
                    a -> a.accountNumber().equals(defaultAccount));
            if (!known) {
                throw new ErrsException.Validation(
                        "unknown default bank account: " + defaultAccount);
            }
        }
        db.inTx(conn -> {
            EngineDb.exec(conn, WRITER_PREFS_UPSERT_SQL,
                    shopId, emptyToNull(companyName), emptyToNull(street),
                    emptyToNull(suite), emptyToNull(cityStateZip),
                    emptyToNull(phoneNumber), emptyToNull(defaultAccount));
            return null;
        });
    }

    /** Default bank account id for writer screens: the maintained
     *  default number when it resolves, else the first account, else
     *  null (empty-state pages render a prompt). */
    public Long defaultBankAccountId() {
        String preferred = (String) writerPrefs().get(
                "defaultBankAccountNumber");
        List<BankAccount> accounts = bankAccounts(null, null);
        if (preferred != null && !preferred.isBlank()) {
            for (BankAccount account : accounts) {
                if (account.accountNumber().equals(preferred)) {
                    return account.bankAccountId();
                }
            }
        }
        return accounts.isEmpty() ? null : accounts.get(0).bankAccountId();
    }

    // ------------------------------------------------------------------
    // Reconciliation (frmCheckReconciliation + frmCheckRecRegister)
    // ------------------------------------------------------------------

    /** bankBalance is the manual statement input (Bank Balance text
     *  box); every other figure is computed with the legacy control
     *  expressions (corpus 11311-11380, 11421-11443). */
    public Recon recon(long bankAccountId, BigDecimal bankBalance) {
        BankAccount account = bankAccount(bankAccountId);
        BigDecimal balance = bankBalance == null ? BigDecimal.ZERO
                : Money.round2(bankBalance);
        return db.inTx(conn -> {
            BigDecimal checkbook = nz(EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(deposit_amount - payment_amount),"
                    + " 0) FROM check_transactions WHERE shop_id = ?"
                    + " AND bank_account_id = ? AND voided = FALSE",
                    rs -> rs.getBigDecimal(1), shopId, bankAccountId));
            BigDecimal unclearedChecks = nz(EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(payment_amount), 0)"
                    + " FROM check_transactions WHERE shop_id = ?"
                    + " AND bank_account_id = ? AND cleared = FALSE"
                    + " AND voided = FALSE",
                    rs -> rs.getBigDecimal(1), shopId, bankAccountId));
            BigDecimal unclearedDeposits = nz(EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(deposit_amount), 0)"
                    + " FROM check_transactions WHERE shop_id = ?"
                    + " AND bank_account_id = ? AND cleared = FALSE",
                    rs -> rs.getBigDecimal(1), shopId, bankAccountId));
            long countChecks = countOne(conn,
                    "SELECT COUNT(*) FROM check_transactions WHERE"
                    + " shop_id = ? AND bank_account_id = ? AND"
                    + " cleared = FALSE AND payment_amount > 0"
                    + " AND voided = FALSE", shopId, bankAccountId);
            long countDeposits = countOne(conn,
                    "SELECT COUNT(*) FROM check_transactions WHERE"
                    + " shop_id = ? AND bank_account_id = ? AND"
                    + " cleared = FALSE AND deposit_amount > 0",
                    shopId, bankAccountId);
            BigDecimal difference = Money.round2(checkbook.subtract(balance));
            BigDecimal unCleared = Money.round2(
                    unclearedDeposits.subtract(unclearedChecks));
            return new Recon(bankAccountId, account.bankName(), balance,
                    Money.round2(checkbook),
                    Money.round2(unclearedChecks),
                    Money.round2(unclearedDeposits), countChecks,
                    countDeposits, difference, unCleared,
                    Money.round2(difference.subtract(unCleared)),
                    account.lastStatementDate(),
                    account.lastStatementBalance());
        });
    }

    /** Reconciliation anchor update (Last Bank Statement Date/Balance
     *  on tblCWBankAccounts — the "Last Reconciliation Date" fields,
     *  corpus 9087-9110). */
    public void saveStatementAnchor(long bankAccountId, LocalDate date,
            BigDecimal balance) {
        bankAccount(bankAccountId);
        final BigDecimal amount = balance == null ? BigDecimal.ZERO
                : Money.fitWidth(balance, 19, 2,
                        "last statement balance");
        db.inTx(conn -> {
            EngineDb.exec(conn, "UPDATE bank_accounts SET"
                    + " last_statement_date = ?, last_statement_balance = ?"
                    + " WHERE shop_id = ? AND bank_account_id = ?",
                    date, amount, shopId, bankAccountId);
            return null;
        });
    }

    // ------------------------------------------------------------------
    // Deposits (frmDeposit; rptDeposit / rptDepositPaySub)
    // ------------------------------------------------------------------

    /** Receipts not yet consolidated into a bank deposit (engine
     *  postings unchanged — deposit_links is traceability only). */
    public List<Map<String, Object>> unlinkedReceipts() {
        return query(UNLINKED_RECEIPTS_SQL,
                List.of(shopId), rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("paymentId", rs.getLong(1));
                    m.put("customerId", rs.getLong(2));
                    m.put("customer", rs.getString(3).trim());
                    m.put("method", rs.getString(4));
                    m.put("amount", rs.getBigDecimal(5));
                    m.put("receivedAt", rs.getString(6));
                    m.put("reference", rs.getString(7));
                    return m;
                });
    }

    /** Deposit entry: one Deposit transaction per selected receipt set
     *  (deposit amount = sum of the linked receipts unless an explicit
     *  amount is given) + the receipt links. */
    public long saveDeposit(Map<String, String> form, List<Long> paymentIds) {
        long accountId = Boundary.id(form.get("bankAccountId"),
                "bank account");
        LocalDate date = Boundary.date(form.get("checkDate"),
                "deposit date");
        if (date == null) {
            date = LocalDate.now();
        }
        String memo = trimText(form.get("memo"), 150, "memo");
        if (paymentIds == null || paymentIds.isEmpty()) {
            throw new ErrsException.Validation(
                    "deposit requires at least one receipt");
        }
        BigDecimal explicit = Boundary.moneyOrNull(form.get("depositAmount"),
                "deposit amount");
        final LocalDate depositDate = date == null
                ? LocalDate.now() : date;
        return db.inTx(conn -> {
            bankAccountRow(conn, accountId);
            BigDecimal sum = BigDecimal.ZERO;
            for (Long paymentId : paymentIds) {
                BigDecimal amount = EngineDb.querySingle(conn,
                        "SELECT amount FROM customer_payments WHERE"
                        + " shop_id = ? AND customer_payment_id = ?"
                        + " AND payment_kind = 'receipt'",
                        rs -> rs.getBigDecimal(1), shopId, paymentId);
                if (amount == null) {
                    throw new ErrsException.NotFound(
                            "receipt " + paymentId);
                }
                Long dup = EngineDb.querySingle(conn,
                        "SELECT link_id FROM deposit_links WHERE"
                        + " shop_id = ? AND customer_payment_id = ?",
                        rs -> rs.getLong(1), shopId, paymentId);
                if (dup != null) {
                    throw new ErrsException.Duplicate(
                            "receipt " + paymentId
                            + " is already linked to a deposit");
                }
                sum = sum.add(Money.round2(amount));
            }
            BigDecimal deposit = Money.fitWidth(
                    explicit == null ? sum : explicit, 19, 2,
                    "deposit amount");
            // QA: the CHECK ck_check_deposit floor (>= 0) — a negative
            // explicit amount escaped as the CHECK-violation Invariant
            // 500 on both profiles; zero stays the documented schema
            // floor (the service-level Deposit rule keeps > 0 for
            // register-written deposits).
            if (deposit.signum() < 0) {
                throw new ErrsException.Validation(
                        "deposit amount cannot be negative");
            }
            long transId = EngineDb.insertReturnKey(conn,
                    "INSERT INTO check_transactions (shop_id,"
                    + " bank_account_id, trans_type, check_number,"
                    + " check_date, payee, payment_amount, deposit_amount,"
                    + " memo, voucher) VALUES (?, ?, 'Deposit', 0, ?, NULL,"
                    + " 0, ?, ?, NULL)",
                    shopId, accountId, depositDate, deposit, emptyToNull(memo));
            for (Long paymentId : paymentIds) {
                EngineDb.exec(conn, "INSERT INTO deposit_links (shop_id,"
                        + " trans_id, customer_payment_id) VALUES (?, ?,"
                        + " ?)", shopId, transId, paymentId);
            }
            return transId;
        });
    }

    /** Deposit detail (rptDeposit "Deposit Detail Information": Work
     *  Order / Company / Customer / Payments / Payment Method / Pay
     *  Date) — the linked receipts of one deposit transaction. */
    public List<Map<String, Object>> depositDetail(long transId) {
        CheckTransaction transaction = transaction(transId);
        if (!"Deposit".equals(transaction.transType())) {
            throw new ErrsException.State(
                    "transaction " + transId + " is not a deposit");
        }
        return query("SELECT p.customer_payment_id,"
                + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                + " COALESCE(c.first_name, ''), ' ',"
                + " COALESCE(c.last_name, ''))) AS customer,"
                + " p.payment_method, p.amount, p.received_at,"
                + " COALESCE(p.reference, '') AS reference"
                + " FROM deposit_links l"
                + " JOIN customer_payments p"
                + " ON p.customer_payment_id = l.customer_payment_id"
                + " AND p.shop_id = l.shop_id"
                + " JOIN customers c ON c.customer_id = p.customer_id"
                + " WHERE l.shop_id = ? AND l.trans_id = ?"
                + " ORDER BY p.payment_method, p.received_at",
                List.of(shopId, transId), rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("paymentId", rs.getLong(1));
                    m.put("customer", rs.getString(2).trim());
                    m.put("method", rs.getString(3));
                    m.put("amount", rs.getBigDecimal(4));
                    m.put("receivedAt", rs.getString(5));
                    m.put("reference", rs.getString(6));
                    return m;
                });
    }

    /** rptDepositPaySub grouping: deposit total per payment method. */
    public Map<String, BigDecimal> depositTotalsByMethod(long transId) {
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        for (Map<String, Object> row : depositDetail(transId)) {
            String method = (String) row.get("method");
            totals.merge(method, (BigDecimal) row.get("amount"),
                    BigDecimal::add);
        }
        totals.replaceAll((k, v) -> Money.round2(v));
        return totals;
    }

    // ------------------------------------------------------------------
    // Cash drawer (frmCashBegin / frmCashDate / frmCashDrawToday /
    //  frmCashDrawEdit + Sub; rptCashDraw)
    // ------------------------------------------------------------------

    /** useCashDraw preference (legacy cboUseCash "Use Cash Draw",
     *  corpus 20690-20698). Unset = enabled (legacy default is not
     *  recoverable from the corpus — documented, not invented). */
    public boolean useCashDraw() {
        String value = readPrefs().get(USE_CASH_DRAW_KEY);
        return value == null || !"No".equals(value);
    }

    public void setUseCashDraw(boolean enabled) {
        db.inTx(conn -> {
            ShopPreferences.write(conn, shopId,
                    Map.of(USE_CASH_DRAW_KEY, enabled ? "Yes" : "No"));
            return null;
        });
    }

    /** frmCashBegin / frmCashDrawToday: the day's Opening Amount row,
     *  null when the day was never maintained ("Please enter the
     *  beginning balance of the Cash Drawer.", corpus 10786-10794). */
    public DrawerDay drawerDay(LocalDate date) {
        if (date == null) {
            throw new ErrsException.Validation("cash date required");
        }
        return querySingle("SELECT cash_date, beginning_balance FROM"
                + " cash_drawer_days WHERE shop_id = ? AND cash_date = ?",
                List.of(shopId, date), rs -> new DrawerDay(
                        rs.getDate(1).toLocalDate(), rs.getBigDecimal(2)));
    }

    /** Day open/close: inserts or updates the day's beginning balance
     *  (uq_cash_drawer_day makes the open idempotent). */
    public void saveDrawerDay(LocalDate date, BigDecimal beginningBalance) {
        if (date == null) {
            throw new ErrsException.Validation("cash date required");
        }
        BigDecimal amount = beginningBalance == null ? BigDecimal.ZERO
                : Money.fitWidth(beginningBalance, 19, 2,
                        "beginning balance");
        if (amount.signum() < 0) {
            throw new ErrsException.Validation(
                    "beginning balance cannot be negative");
        }
        db.inTx(conn -> {
            DrawerDay existing = EngineDb.querySingle(conn,
                    "SELECT cash_date, beginning_balance FROM"
                    + " cash_drawer_days WHERE shop_id = ? AND cash_date"
                    + " = ?", rs -> new DrawerDay(
                            rs.getDate(1).toLocalDate(),
                            rs.getBigDecimal(2)), shopId, date);
            if (existing == null) {
                EngineDb.exec(conn, "INSERT INTO cash_drawer_days"
                        + " (shop_id, cash_date, beginning_balance)"
                        + " VALUES (?, ?, ?)", shopId, date, amount);
            } else {
                EngineDb.exec(conn, "UPDATE cash_drawer_days SET"
                        + " beginning_balance = ? WHERE shop_id = ?"
                        + " AND cash_date = ?", amount, shopId, date);
            }
            return null;
        });
    }

    /** frmCashDate / frmCashDrawEdit(+Sub): the maintained days in the
     *  range, newest first (legacy ORDER BY CashDate DESC, corpus
     *  10956). */
    public List<DrawerDay> drawerRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ErrsException.Validation(
                    "from date must not be after to date");
        }
        StringBuilder sql = new StringBuilder(
                "SELECT cash_date, beginning_balance FROM cash_drawer_days"
                + " WHERE shop_id = ?");
        List<Object> args = new ArrayList<>(List.of(shopId));
        if (from != null) {
            sql.append(" AND cash_date >= ?");
            args.add(from);
        }
        if (to != null) {
            sql.append(" AND cash_date <= ?");
            args.add(to);
        }
        sql.append(" ORDER BY cash_date DESC");
        return query(sql.toString(), args,
                rs -> new DrawerDay(rs.getDate(1).toLocalDate(),
                        rs.getBigDecimal(2)));
    }

    /** Cash Drawer Reconciliation for one day: BeginBalance + Checks +
     *  Cash = Day Ending Cash Draw Balance (rptCashDraw, corpus
     *  39876-39915). Checks/Cash come from the engine's receipt tender
     *  rows (payment_method CHECK = Checks, everything else = Cash);
     *  the engine already posted those receipts, so nothing new is
     *  journalized here. */
    public DrawerTotals drawerTotals(LocalDate date) {
        if (date == null) {
            throw new ErrsException.Validation("cash date required");
        }
        DrawerDay day = drawerDay(date);
        BigDecimal begin = day == null ? BigDecimal.ZERO
                : day.beginningBalance();
        return db.inTx(conn -> {
            BigDecimal checks = nz(EngineDb.querySingle(conn,
                    DRAWER_TENDER_CHECKS_SQL,
                    rs -> rs.getBigDecimal(1), shopId,
                    java.sql.Timestamp.valueOf(date.atStartOfDay()),
                    java.sql.Timestamp.valueOf(date.plusDays(1)
                            .atStartOfDay())));
            BigDecimal cash = nz(EngineDb.querySingle(conn,
                    DRAWER_TENDER_CASH_SQL,
                    rs -> rs.getBigDecimal(1), shopId,
                    java.sql.Timestamp.valueOf(date.atStartOfDay()),
                    java.sql.Timestamp.valueOf(date.plusDays(1)
                            .atStartOfDay())));
            return new DrawerTotals(date, Money.round2(begin),
                    Money.round2(checks), Money.round2(cash),
                    Money.round2(begin.add(checks).add(cash)),
                    day != null);
        });
    }

    // ------------------------------------------------------------------
    // Payroll pay types (frmPRPayType / QuickList / NotInList)
    // ------------------------------------------------------------------

    public List<PayType> payTypes() {
        return query("SELECT pay_type_id, pay_desc, short_name, frequency,"
                + " hours_per_unit, sys_pay_type, w2_box_code, ot_enabled,"
                + " ot_quantity, ot_rate, ot_pay_type_id, default_exp_acct"
                + " FROM pay_types WHERE shop_id = ? ORDER BY pay_desc",
                List.of(shopId), BankingService::mapPayType);
    }

    /** frmPRPayType maintenance. The NotInList "would you like to add
     *  it?" path (corpus 77782-77785) is the same save with only the
     *  description filled; duplicate description is a Duplicate
     *  (uq_pay_type_desc). defaultExpAcct validates against
     *  ledger_accounts when provided (legacy NOT NULL has no ERRS
     *  consumer — migration 0022 header). */
    public long savePayType(Map<String, String> form, Long id) {
        String desc = Boundary.requiredText(form.get("payDesc"),
                "pay description");
        if (desc.length() > 20) {
            throw new ErrsException.Validation(
                    "pay description is too long (20)");
        }
        String shortName = trimText(form.get("shortName"), 8,
                "short name");
        Long frequency = Boundary.idOrNull(form.get("frequency"),
                "frequency");
        Double hoursPerUnit = parseDouble(form.get("hoursPerUnit"),
                "hours per unit");
        Integer sysPayType = parseInt(form.get("sysPayType"),
                "system pay type");
        Integer w2BoxCode = parseInt(form.get("w2BoxCode"), "W2 box code");
        boolean otEnabled = "true".equals(form.get("otEnabled"))
                || "on".equals(form.get("otEnabled"))
                || "Yes".equals(form.get("otEnabled"));
        Double otQuantity = parseDouble(form.get("otQuantity"),
                "OT quantity");
        Double otRate = parseDouble(form.get("otRate"), "OT rate");
        Long otPayTypeId = Boundary.idOrNull(form.get("otPayTypeId"),
                "OT pay type");
        Long defaultExpAcct = Boundary.idOrNull(form.get("defaultExpAcct"),
                "default expense account");
        return db.inTx(conn -> {
            List<Object> dupArgs = new ArrayList<>(
                    List.of(shopId, desc));
            if (id != null) {
                dupArgs.add(id);
            }
            Long dup = EngineDb.querySingle(conn,
                    "SELECT pay_type_id FROM pay_types WHERE shop_id = ?"
                    + " AND pay_desc = ?"
                    + (id == null ? "" : " AND pay_type_id <> ?"),
                    rs -> rs.getLong(1), dupArgs.toArray());
            if (dup != null) {
                throw new ErrsException.Duplicate(
                        "pay type already exists: " + desc);
            }
            if (defaultExpAcct != null) {
                Long account = EngineDb.querySingle(conn,
                        "SELECT ledger_account_id FROM ledger_accounts"
                        + " WHERE shop_id = ? AND ledger_account_id = ?",
                        rs -> rs.getLong(1), shopId, defaultExpAcct);
                if (account == null) {
                    throw new ErrsException.Validation(
                            "unknown default expense account: "
                            + defaultExpAcct);
                }
            }
            // QA F7: the OT reference matters (the delete guard counts
            // ot_pay_type_id consumers) — an existence check before
            // INSERT, the same requireRef shape as defaultExpAcct.
            if (otPayTypeId != null) {
                Long ot = EngineDb.querySingle(conn,
                        "SELECT pay_type_id FROM pay_types WHERE"
                        + " shop_id = ? AND pay_type_id = ?",
                        rs -> rs.getLong(1), shopId, otPayTypeId);
                if (ot == null) {
                    throw new ErrsException.Validation(
                            "unknown OT pay type: " + otPayTypeId);
                }
            }
            if (id == null) {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO pay_types (shop_id, pay_desc,"
                        + " short_name, frequency, hours_per_unit,"
                        + " sys_pay_type, w2_box_code, ot_enabled,"
                        + " ot_quantity, ot_rate, ot_pay_type_id,"
                        + " default_exp_acct) VALUES (?, ?, ?, ?, ?, ?,"
                        + " ?, ?, ?, ?, ?, ?)",
                        shopId, desc, emptyToNull(shortName), frequency,
                        hoursPerUnit, sysPayType, w2BoxCode, otEnabled,
                        otQuantity, otRate, otPayTypeId, defaultExpAcct);
            }
            payTypeRow(conn, id);
            EngineDb.exec(conn, "UPDATE pay_types SET pay_desc = ?,"
                    + " short_name = ?, frequency = ?, hours_per_unit = ?,"
                    + " sys_pay_type = ?, w2_box_code = ?, ot_enabled = ?,"
                    + " ot_quantity = ?, ot_rate = ?, ot_pay_type_id = ?,"
                    + " default_exp_acct = ? WHERE shop_id = ? AND"
                    + " pay_type_id = ?",
                    desc, emptyToNull(shortName), frequency, hoursPerUnit,
                    sysPayType, w2BoxCode, otEnabled, otQuantity, otRate,
                    otPayTypeId, defaultExpAcct, shopId, id);
            return id;
        });
    }

    /** Legacy delete guard: "Are you sure want to delete this Payroll
     *  Type?-" (corpus ~79530). No ERRS payroll consumer exists yet, so
     *  the only guard is self-reference (OT pay type). */
    public void deletePayType(long payTypeId) {
        db.inTx(conn -> {
            payTypeRow(conn, payTypeId);
            Long used = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM pay_types WHERE shop_id = ?"
                    + " AND ot_pay_type_id = ?", rs -> rs.getLong(1),
                    shopId, payTypeId);
            if (used != null && used > 0) {
                throw new ErrsException.State(
                        "pay type is the OT type of " + used
                        + " other pay type(s)");
            }
            EngineDb.exec(conn, "DELETE FROM pay_types WHERE shop_id = ?"
                    + " AND pay_type_id = ?", shopId, payTypeId);
            return null;
        });
    }

    public PayType payType(long payTypeId) {
        PayType type = querySingle(
                "SELECT pay_type_id, pay_desc, short_name, frequency,"
                + " hours_per_unit, sys_pay_type, w2_box_code, ot_enabled,"
                + " ot_quantity, ot_rate, ot_pay_type_id, default_exp_acct"
                + " FROM pay_types WHERE shop_id = ? AND pay_type_id = ?",
                List.of(shopId, payTypeId), BankingService::mapPayType);
        if (type == null) {
            throw new ErrsException.NotFound("pay type " + payTypeId);
        }
        return type;
    }

    // ------------------------------------------------------------------
    // Check-face helper (legacy Field34 =NumWord([Amount]))
    // ------------------------------------------------------------------

    /** Amount in words for the check face ("One Hundred Three And
     *  50/100" — the legacy NumWord shape; the template prints the
     *  "Dollars" label). */
    public static String numberToWords(BigDecimal amount) {
        long dollars = amount.setScale(0, java.math.RoundingMode.DOWN)
                .longValueExact();
        int cents = Math.abs(amount.movePointRight(2)
                .setScale(0, java.math.RoundingMode.DOWN)
                .remainder(BigDecimal.valueOf(100)).intValue());
        long magnitude = Math.abs(dollars);
        String words = magnitude == 0 ? "Zero" : integers(magnitude)
                + " Dollar" + (magnitude == 1 ? "" : "s");
        if (cents > 0) {
            words += " And " + cents + "/100";
        }
        return dollars < 0 ? "Minus " + words : words;
    }

    private static final String[] ONES = {"Zero", "One", "Two", "Three",
        "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten",
        "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen",
        "Sixteen", "Seventeen", "Eighteen", "Nineteen"};
    private static final String[] TENS = {"", "", "Twenty", "Thirty",
        "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety"};
    private static final String[] SCALES = {"", " Thousand", " Million",
        " Billion", " Trillion"};

    private static String integers(long value) {
        if (value == 0) {
            return "Zero";
        }
        if (value < 0) {
            return "Minus " + integers(-value);
        }
        String[] parts = new String[SCALES.length];
        long rest = value;
        for (int scale = 0; rest > 0; scale++, rest /= 1000) {
            long chunk = rest % 1000;
            if (chunk != 0) {
                parts[scale] = hundreds(chunk) + SCALES[scale];
            }
        }
        StringBuilder out = new StringBuilder();
        for (int scale = parts.length - 1; scale >= 0; scale--) {
            if (parts[scale] == null) {
                continue;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(parts[scale]);
        }
        return out.toString();
    }

    private static String hundreds(long chunk) {
        StringBuilder out = new StringBuilder();
        long hundredsPart = chunk / 100;
        long rest = chunk % 100;
        if (hundredsPart > 0) {
            out.append(ONES[(int) hundredsPart]).append(" Hundred");
        }
        if (rest > 0) {
            if (out.length() > 0) {
                out.append(' ');
            }
            if (rest < 20) {
                out.append(ONES[(int) rest]);
            } else {
                out.append(TENS[(int) (rest / 10)]);
                if (rest % 10 != 0) {
                    out.append('-').append(ONES[(int) (rest % 10)]);
                }
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private Map<String, String> readPrefs() {
        try (Connection conn = ds.getConnection()) {
            return ShopPreferences.read(conn, shopId, false).values();
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "banking prefs read failed", e);
        }
    }

    private long nextCheckNumberLocked(Connection conn, long accountId) throws SQLException {
        BankAccount account = bankAccountRow(conn, accountId);
        Long max = EngineDb.querySingle(conn,
                "SELECT COALESCE(MAX(check_number), 0)"
                + " FROM check_transactions WHERE shop_id = ?"
                + " AND bank_account_id = ?",
                rs -> rs.getLong(1), shopId, accountId);
        long base = account.startingCheckNumber() == null ? 0
                : account.startingCheckNumber();
        return Math.max(base, max == null ? 0 : max) + 1;
    }

    private static void rememberPayee(Connection conn, long shopId,
            String payee) throws SQLException {
        Long dup = EngineDb.querySingle(conn,
                "SELECT payee_id FROM check_payees WHERE shop_id = ?"
                + " AND payee_name = ?", rs -> rs.getLong(1), shopId,
                payee);
        if (dup == null) {
            EngineDb.exec(conn, "INSERT INTO check_payees (shop_id,"
                    + " payee_name) VALUES (?, ?)", shopId, payee);
        }
    }

    private void rememberPayee(Connection conn, String payee) throws SQLException {
        rememberPayee(conn, shopId, payee);
    }

    private BankAccount bankAccountRow(Connection conn, long id) throws SQLException {
        BankAccount account = EngineDb.querySingle(conn,
                "SELECT bank_account_id, account_number, account_type,"
                + " bank_name, aba_number, street, suite, city,"
                + " state_province, zip_postal_code, country, contact_name,"
                + " phone_number, fax_number, starting_check_number,"
                + " last_statement_date, last_statement_balance"
                + " FROM bank_accounts WHERE shop_id = ? AND"
                + " bank_account_id = ?",
                BankingService::mapAccount, shopId, id);
        if (account == null) {
            throw new ErrsException.NotFound("bank account " + id);
        }
        return account;
    }

    private PayType payTypeRow(Connection conn, long id) throws SQLException {
        PayType type = EngineDb.querySingle(conn,
                "SELECT pay_type_id, pay_desc, short_name, frequency,"
                + " hours_per_unit, sys_pay_type, w2_box_code, ot_enabled,"
                + " ot_quantity, ot_rate, ot_pay_type_id, default_exp_acct"
                + " FROM pay_types WHERE shop_id = ? AND pay_type_id = ?",
                BankingService::mapPayType, shopId, id);
        if (type == null) {
            throw new ErrsException.NotFound("pay type " + id);
        }
        return type;
    }

    private CheckTransaction transaction(Connection conn, long transId) throws SQLException {
        CheckTransaction transaction = EngineDb.querySingle(conn,
                "SELECT trans_id, bank_account_id, trans_type,"
                + " check_number, check_date, payee, payment_amount,"
                + " deposit_amount, memo, voucher, cleared, voided,"
                + " printed FROM check_transactions WHERE shop_id = ?"
                + " AND trans_id = ?",
                BankingService::mapTransaction, shopId, transId);
        if (transaction == null) {
            throw new ErrsException.NotFound("transaction " + transId);
        }
        return transaction;
    }

    private long countOne(Connection conn, String sql, Object... args) throws SQLException {
        Long count = EngineDb.querySingle(conn, sql, rs -> rs.getLong(1),
                args);
        return count == null ? 0 : count;
    }

    private <T> List<T> query(String sql, List<Object> args,
            EngineDb.RowMapper<T> mapper) {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn, sql, mapper, args.toArray());
        } catch (SQLException e) {
            throw new ErrsException.Invariant("banking read failed", e);
        }
    }

    private <T> T querySingle(String sql, List<Object> args,
            EngineDb.RowMapper<T> mapper) {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.querySingle(conn, sql, mapper,
                    args.toArray());
        } catch (SQLException e) {
            throw new ErrsException.Invariant("banking read failed", e);
        }
    }

    private static BankAccount mapAccount(java.sql.ResultSet rs)
            throws SQLException {
        return new BankAccount(rs.getLong(1), rs.getString(2),
                rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getString(11),
                rs.getString(12), rs.getString(13), rs.getString(14),
                rs.getObject(15) == null ? null : rs.getLong(15),
                rs.getDate(16) == null ? null : rs.getDate(16).toLocalDate(),
                rs.getBigDecimal(17));
    }

    private static CheckTransaction mapTransaction(
            java.sql.ResultSet rs) throws SQLException {
        return new CheckTransaction(rs.getLong(1), rs.getLong(2),
                rs.getString(3), rs.getLong(4),
                rs.getDate(5) == null ? null : rs.getDate(5).toLocalDate(),
                rs.getString(6), nz(rs.getBigDecimal(7)),
                nz(rs.getBigDecimal(8)), rs.getString(9),
                rs.getString(10), rs.getBoolean(11), rs.getBoolean(12),
                rs.getBoolean(13));
    }

    private static PayType mapPayType(java.sql.ResultSet rs)
            throws SQLException {
        return new PayType(rs.getLong(1), rs.getString(2),
                rs.getString(3),
                rs.getObject(4) == null ? null : rs.getLong(4),
                rs.getObject(5) == null ? null : rs.getDouble(5),
                rs.getObject(6) == null ? null : rs.getInt(6),
                rs.getObject(7) == null ? null : rs.getInt(7),
                rs.getBoolean(8),
                rs.getObject(9) == null ? null : rs.getDouble(9),
                rs.getObject(10) == null ? null : rs.getDouble(10),
                rs.getObject(11) == null ? null : rs.getLong(11),
                rs.getObject(12) == null ? null : rs.getLong(12));
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static String trim50(String value, String field) {
        return trimText(value, 50, field);
    }

    private static String trimText(String value, int max, String field) {
        String text = Boundary.text(value);
        if (text != null && text.length() > max) {
            throw new ErrsException.Validation(
                    field + " is too long (" + max + ")");
        }
        return text;
    }

    private static long parseLong(String value, String field) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + value);
        }
    }

    private static Double parseDouble(String value, String field) {
        String text = Boundary.text(value);
        if (text == null) {
            return null;
        }
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + value);
        }
    }

    private static Integer parseInt(String value, String field) {
        String text = Boundary.text(value);
        if (text == null) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + value);
        }
    }
}
