package net.errs.internal.reports.banking;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/** Banking-lane bank account listing (legacy rptBankAccounts /
 *  rptBankAccountListing over tblCWBankAccounts,
 *  kb/03-db-schema-raw.sql:280-299). The pre-existing
 *  ap/BankAccountsReport placeholder queries ledger_accounts; this
 *  family reads the real bank master (migration 0022 bank_accounts).
 *  Filters: accountType (exact), bankName (LIKE). */
@Component
public class BankingBankAccountsReport implements ReportFamily {

    private final ReportService reports;

    public BankingBankAccountsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "banking-bank-accounts";
    }

    @Override
    public String reportName() {
        return "Banking Bank Accounts";
    }

    @Override
    public String category() {
        return "Banking";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("accountNumber",
                        "Account Number"),
                ReportService.Column.text("accountType", "Type"),
                ReportService.Column.text("bankName", "Bank Name"),
                ReportService.Column.text("abaNumber", "ABA"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("stateProvince", "State"),
                ReportService.Column.number("startingCheckNumber",
                        "Starting Check #"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        StringBuilder where = new StringBuilder(" WHERE b.shop_id = ?");
        Object type = params.filters().get("accountType");
        if (type != null && !type.toString().isBlank()) {
            where.append(" AND b.account_type = ?");
            args.add(type.toString().trim());
        }
        Object bank = params.filters().get("bankName");
        if (bank != null && !bank.toString().isBlank()) {
            where.append(" AND b.bank_name LIKE ?");
            args.add("%" + bank.toString().trim() + "%");
        }
        String fromWhere = " FROM bank_accounts b" + where;
        String baseQuery = """
                SELECT b.account_number AS accountNumber,
                       COALESCE(b.account_type, '') AS accountType,
                       b.bank_name AS bankName,
                       COALESCE(b.aba_number, '') AS abaNumber,
                       COALESCE(b.city, '') AS city,
                       COALESCE(b.state_province, '') AS stateProvince,
                       b.starting_check_number AS startingCheckNumber
                """ + fromWhere + """

                 ORDER BY b.account_number
                """;
        return reports.executeReport(baseQuery,
                "SELECT COUNT(*) " + fromWhere, args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        // The legacy report names stay mapped to their placeholder
        // families (registry zero-duplicate rule); this family is the
        // true-table data source behind the banking print surfaces.
        return List.of();
    }
}
