package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Warranty report family (warranty): warranty-flagged work performed.
 * Consolidates rptWarrantyLabor, rptWarrantyParts and
 * rptWarrantyWorkPerformed (kb/12-report-matrix) into one row set with a
 * lineKind discriminator ('labor'/'parts'); the "kind" filter selects a
 * single section. Amounts follow WoCalculator line semantics. Note:
 * work_order_sublets carries no warranty flag in errs_db_2, so sublet
 * lines are out of scope (rptWarrantyWorkPerformed = work performed on
 * the WO, covered by the labor/parts sections).
 */
@Component
public class WarrantyReport extends WoReportSupport implements ReportFamily {

    public WarrantyReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "warranty";
    }

    @Override
    public String reportName() {
        return "Warranty";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("lineKind", "Kind"),
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("woDate", "WO Date"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.money("amount", "Amount")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();

        String laborBranch = """
                SELECT 'labor' AS lineKind,
                       w.work_order_number AS woNumber,
                       DATE(w.received_at) AS woDate,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       wl.description AS description,
                       ROUND(COALESCE(wl.estimated_hours, 0)
                           * wl.hourly_rate, 2) AS amount
                FROM work_order_labor wl
                JOIN work_orders w ON w.work_order_id = wl.work_order_id
                JOIN customers c ON c.customer_id = w.customer_id
                WHERE w.shop_id = ?
                  AND w.deleted_at IS NULL
                  AND wl.warranty = 1
                """.stripTrailing();
        args.add(shopId());
        laborBranch += dateTimeRange("w.received_at", params, args);
        laborBranch += filterEqId("customerId", "w.customer_id", params, args);

        String partsBranch = """
                SELECT 'parts' AS lineKind,
                       w.work_order_number AS woNumber,
                       DATE(w.received_at) AS woDate,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       wp.description AS description,
                       ROUND(wp.quantity * wp.unit_price, 2)
                           + wp.core_charge + wp.hazardous_charge
                           + wp.federal_excise_tax AS amount
                FROM work_order_parts wp
                JOIN work_orders w ON w.work_order_id = wp.work_order_id
                JOIN customers c ON c.customer_id = w.customer_id
                WHERE w.shop_id = ?
                  AND w.deleted_at IS NULL
                  AND wp.warranty = 1
                """.stripTrailing();
        args.add(shopId());
        partsBranch += dateTimeRange("w.received_at", params, args);
        partsBranch += filterEqId("customerId", "w.customer_id", params, args);

        String union = laborBranch + "\nUNION ALL\n" + partsBranch;

        // Optional "kind" filter binds after the branch params.
        List<Object> allArgs = new ArrayList<>(args);
        String kindClause = "";
        String kind = filterVal(params, "kind");
        if (kind != null) {
            kindClause = " WHERE t.lineKind = ?";
            allArgs.add(kind);
        }

        String baseQuery = "SELECT t.* FROM (" + union + ") t"
                + kindClause + " ORDER BY t.woDate DESC, t.woNumber";
        String countQuery = "SELECT COUNT(*) FROM (" + union + ") t"
                + kindClause;
        String totalsQuery = "SELECT COALESCE(SUM(t.amount), 0) AS amount"
                + " FROM (" + union + ") t" + kindClause;

        return execute(baseQuery, countQuery, totalsQuery, allArgs, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptWarrantyLabor", "rptWarrantyParts",
                "rptWarrantyWorkPerformed");
    }
}
