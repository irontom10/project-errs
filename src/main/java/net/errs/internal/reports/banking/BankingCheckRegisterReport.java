package net.errs.internal.reports.banking;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/** Banking-lane check register (legacy rptCheckRegister over
 *  tblCWCheckWriter, kb/03-db-schema-raw.sql:300-316). The pre-existing
 *  system/CheckRegisterReport placeholder queries vendor_payments —
 *  the AP payment table, not the check writer — so this family reads
 *  the real ledger (migration 0022 check_transactions). The running
 *  Balance is the legacy DSum semantics (corpus 11311-11380): a
 *  windowed sum of deposit - payment over non-void rows ordered by
 *  date/id. Filters: account (bank_account_id), view=uncleared,
 *  from/to on check_date. */
@Component
public class BankingCheckRegisterReport implements ReportFamily {

    private final ReportService reports;

    public BankingCheckRegisterReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "banking-check-register";
    }

    @Override
    public String reportName() {
        return "Banking Check Register";
    }

    @Override
    public String category() {
        return "Banking";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("checkDate", "Check Date"),
                ReportService.Column.number("checkNumber", "Check #"),
                ReportService.Column.text("transType", "Trans Type"),
                ReportService.Column.text("payee", "Payee"),
                ReportService.Column.money("payment", "Payment"),
                ReportService.Column.money("deposit", "Deposit"),
                ReportService.Column.text("cleared", "Cleared"),
                ReportService.Column.text("voided", "Void"),
                ReportService.Column.money("balance", "Balance"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        StringBuilder where = new StringBuilder(" WHERE t.shop_id = ?");
        Object account = params.filters().get("account");
        if (account != null && !account.toString().isBlank()) {
            where.append(" AND t.bank_account_id = ?");
            args.add(BankingReportFilters.id(account, "account"));
        }
        if ("uncleared".equals(String.valueOf(
                params.filters().get("view")))) {
            where.append(" AND t.cleared = FALSE");
        }
        BankingReportFilters.dateRange(where, args, "t.check_date",
                params.from(), params.to());
        String fromWhere = """
                 FROM check_transactions t""" + where;
        String baseQuery = """
                SELECT t.check_date AS checkDate,
                       t.check_number AS checkNumber,
                       t.trans_type AS transType,
                       COALESCE(t.payee, '') AS payee,
                       t.payment_amount AS payment,
                       t.deposit_amount AS deposit,
                       t.cleared AS cleared,
                       t.voided AS voided,
                       SUM(CASE WHEN t.voided THEN 0
                            ELSE t.deposit_amount - t.payment_amount
                            END) OVER (
                             ORDER BY t.check_date, t.trans_id
                             ROWS UNBOUNDED PRECEDING) AS balance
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
