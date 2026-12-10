package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * WO Estimate family (wo-estimate): per-estimate breakdown by line kind.
 *
 * <p>Consolidates 9 legacy report objects: the shop estimate template
 * variants (FAST InvoiceEst, FloridaEst, NissanHondaEst, RennsportEst,
 * Santa Ana DieselEst — template passed through as the "template" filter
 * and surfaced in result metadata), the numbered variants (rptEstimate1-3)
 * and the estimate labor subreport (rptWOEstimateLaborSub).
 *
 * <p>Line amounts: round2(quantity x unit_price) per line (WoCalculator
 * semantics); estimateTotal subtracts discount lines from the gross.
 */
@Component
public class WoEstimateReport extends WoReportSupport implements ReportFamily {

    public WoEstimateReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-estimate";
    }

    @Override
    public String reportName() {
        return "WO Estimate";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("estimateNumber", "Estimate #"),
                ReportService.Column.date("estimateDate", "Estimate Date"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.money("laborTotal", "Labor"),
                ReportService.Column.money("partsTotal", "Parts"),
                ReportService.Column.money("subletTotal", "Sublet"),
                ReportService.Column.money("estimateTotal", "Estimate Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = """
                FROM estimates e
                JOIN customers c ON c.customer_id = e.customer_id
                LEFT JOIN assets a ON a.asset_id = e.asset_id
                WHERE e.shop_id = ?
                  AND e.status <> 'void'
                """;
        fromWhere += dateTimeRange("e.created_at", params, args)
                + filterEqId("customerId", "e.customer_id", params, args)
                + filterEq("status", "e.status", params, args);

        String selectEst = """
                SELECT e.estimate_number AS estimateNumber,
                       DATE(e.created_at) AS estimateDate,
                       e.status AS status,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       COALESCE(a.unit_number, '') AS vehicle,
                       (SELECT COALESCE(SUM(ROUND(el.quantity * el.unit_price, 2)), 0)
                          FROM estimate_lines el
                         WHERE el.estimate_id = e.estimate_id
                           AND el.line_kind = 'labor') AS laborTotal,
                       (SELECT COALESCE(SUM(ROUND(el.quantity * el.unit_price, 2)), 0)
                          FROM estimate_lines el
                         WHERE el.estimate_id = e.estimate_id
                           AND el.line_kind = 'part') AS partsTotal,
                       (SELECT COALESCE(SUM(ROUND(el.quantity * el.unit_price, 2)), 0)
                          FROM estimate_lines el
                         WHERE el.estimate_id = e.estimate_id
                           AND el.line_kind = 'sublet') AS subletTotal,
                       (SELECT COALESCE(SUM(CASE
                             WHEN el.line_kind = 'discount'
                             THEN -ROUND(el.quantity * el.unit_price, 2)
                             ELSE ROUND(el.quantity * el.unit_price, 2) END), 0)
                          FROM estimate_lines el
                         WHERE el.estimate_id = e.estimate_id) AS estimateTotal
                """.stripTrailing() + "\n" + fromWhere;

        String baseQuery = selectEst + " ORDER BY e.created_at DESC,"
                + " e.estimate_number";
        String countQuery = "SELECT COUNT(*) " + fromWhere;
        String totalsQuery = "SELECT COALESCE(SUM(t.laborTotal), 0)"
                + " AS laborTotal,"
                + " COALESCE(SUM(t.partsTotal), 0) AS partsTotal,"
                + " COALESCE(SUM(t.subletTotal), 0) AS subletTotal,"
                + " COALESCE(SUM(t.estimateTotal), 0) AS estimateTotal"
                + " FROM (" + selectEst + ") t";

        return withTemplate(execute(baseQuery, countQuery, totalsQuery,
                args, params, columns()), params);
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("FAST InvoiceEst", "FloridaEst", "NissanHondaEst",
                "RennsportEst", "Santa Ana DieselEst",
                "rptEstimate1", "rptEstimate2", "rptEstimate3",
                "rptWOEstimateLaborSub");
    }
}
