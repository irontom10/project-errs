package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * QE Labor Sub (qe-labor-sub): labor lines of quick estimates.
 * Consolidates rptQELaborSub and rptQELaborSubCustom
 * (kb/12-report-matrix). Amount = round2(quantity x unit_price).
 */
@Component
public class QeLaborSubReport extends WoReportSupport implements ReportFamily {

    public QeLaborSubReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "qe-labor-sub";
    }

    @Override
    public String reportName() {
        return "QE Labor Sub";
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
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("quantity", "Qty"),
                ReportService.Column.money("unitPrice", "Unit Price"),
                ReportService.Column.money("amount", "Amount")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = """
                FROM estimate_lines el
                JOIN estimates e ON e.estimate_id = el.estimate_id
                JOIN customers c ON c.customer_id = e.customer_id
                WHERE e.shop_id = ?
                  AND el.line_kind = 'labor'
                """;
        fromWhere += dateTimeRange("e.created_at", params, args);
        fromWhere += filterEqId("customerId", "e.customer_id", params, args);

        String baseQuery = """
                SELECT e.estimate_number AS estimateNumber,
                       DATE(e.created_at) AS estimateDate,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       el.description AS description,
                       el.quantity AS quantity,
                       el.unit_price AS unitPrice,
                       ROUND(el.quantity * el.unit_price, 2) AS amount
                """.stripTrailing() + "\n" + fromWhere
                + " ORDER BY e.created_at DESC, el.line_number";

        String countQuery = "SELECT COUNT(*) " + fromWhere;
        String totalsQuery = "SELECT COALESCE(SUM(el.quantity), 0)"
                + " AS quantity,"
                + " COALESCE(SUM(ROUND(el.quantity * el.unit_price, 2)), 0)"
                + " AS amount" + " " + fromWhere;

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptQELaborSub", "rptQELaborSubCustom");
    }
}
