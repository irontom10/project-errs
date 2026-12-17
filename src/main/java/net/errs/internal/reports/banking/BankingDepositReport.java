package net.errs.internal.reports.banking;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/** Banking-lane deposits (legacy rptDeposit / rptDepositPaySub,
 *  kb/04-mde-objects.tsv:500-501). Deposits are trans_type=
 *  'Deposit' rows of the check register (kb/05-query-sql.sql:316);
 *  the receipt count comes from deposit_links (traceability only —
 *  the engine posted the receipts). The pre-existing ap/DepositReport
 *  placeholder queries vendor_payments; this family reads the real
 *  ledger (migration 0022). Filters: account, from/to. */
@Component
public class BankingDepositReport implements ReportFamily {

    private final ReportService reports;

    public BankingDepositReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "banking-deposit";
    }

    @Override
    public String reportName() {
        return "Banking Deposits";
    }

    @Override
    public String category() {
        return "Banking";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("depositDate", "Deposit Date"),
                ReportService.Column.text("accountNumber", "Account"),
                ReportService.Column.text("bankName", "Bank"),
                ReportService.Column.text("memo", "Memo"),
                ReportService.Column.number("receiptCount", "Receipts"),
                ReportService.Column.money("depositAmount",
                        "Deposit Amount"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        StringBuilder where = new StringBuilder(
                " WHERE t.shop_id = ? AND t.trans_type = 'Deposit'");
        Object account = params.filters().get("account");
        if (account != null && !account.toString().isBlank()) {
            where.append(" AND t.bank_account_id = ?");
            args.add(BankingReportFilters.id(account, "account"));
        }
        BankingReportFilters.dateRange(where, args, "t.check_date",
                params.from(), params.to());
        String fromWhere = """
                 FROM check_transactions t
                 JOIN bank_accounts b
                       ON b.bank_account_id = t.bank_account_id
                       AND b.shop_id = t.shop_id""" + where;
        String baseQuery = """
                SELECT t.check_date AS depositDate,
                       b.account_number AS accountNumber,
                       b.bank_name AS bankName,
                       COALESCE(t.memo, '') AS memo,
                       (SELECT COUNT(*) FROM deposit_links l
                         WHERE l.shop_id = t.shop_id
                           AND l.trans_id = t.trans_id)
                           AS receiptCount,
                       t.deposit_amount AS depositAmount
                """ + fromWhere + """

                 ORDER BY t.check_date, t.trans_id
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
