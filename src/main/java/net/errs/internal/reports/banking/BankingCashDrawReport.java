package net.errs.internal.reports.banking;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/** Banking-lane cash drawer (legacy rptCashDraw, corpus 39876-39915:
 *  BeginBalance + Checks + Cash = "Day Ending Cash Draw Balance").
 *  One row per maintained cash_drawer_days day; Checks/Cash sum the
 *  engine's receipt tender rows (payment_method CHECK = Checks,
 *  everything else = Cash — the legacy runtime tblTempCashDrawTotals
 *  had no table of its own). DATE() day equality keeps the SQL
 *  portable (H2 MODE=MySQL + MySQL). The pre-existing system/
 *  CashDrawReport placeholder reads journal entries; this family
 *  reads the real drawer tables (migration 0022). Filters: from/to
 *  on cash_date. */
@Component
public class BankingCashDrawReport implements ReportFamily {

    private final ReportService reports;

    public BankingCashDrawReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "banking-cash-draw";
    }

    @Override
    public String reportName() {
        return "Banking Cash Drawer";
    }

    @Override
    public String category() {
        return "Banking";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("cashDate", "Cash Date"),
                ReportService.Column.money("beginBalance",
                        "BeginBalance"),
                ReportService.Column.money("checks", "Checks"),
                ReportService.Column.money("cash", "Cash"),
                ReportService.Column.money("ending",
                        "Day Ending Cash Draw Balance"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        StringBuilder where = new StringBuilder(" WHERE d.shop_id = ?");
        BankingReportFilters.dateRange(where, args, "d.cash_date",
                params.from(), params.to());
        String checks = """
                 (SELECT COALESCE(SUM(p.amount), 0)
                    FROM customer_payments p
                   WHERE p.shop_id = d.shop_id
                     AND p.payment_kind = 'receipt'
                     AND p.payment_method = 'CHECK'
                     AND DATE(p.received_at) = d.cash_date)""";
        String cash = """
                 (SELECT COALESCE(SUM(p.amount), 0)
                    FROM customer_payments p
                   WHERE p.shop_id = d.shop_id
                     AND p.payment_kind = 'receipt'
                     AND p.payment_method <> 'CHECK'
                     AND DATE(p.received_at) = d.cash_date)""";
        String fromWhere = " FROM cash_drawer_days d" + where;
        String baseQuery = "SELECT d.cash_date AS cashDate,"
                + " d.beginning_balance AS beginBalance,"
                + checks + " AS checks,"
                + cash + " AS cash,"
                + " d.beginning_balance + " + checks + " + " + cash
                + " AS ending"
                + fromWhere
                + " ORDER BY d.cash_date DESC";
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
