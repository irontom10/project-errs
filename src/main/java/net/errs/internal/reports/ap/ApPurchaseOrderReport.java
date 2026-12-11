package net.errs.internal.reports.ap;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Purchase Order report: legacy rptAPPurchaseOrder.
 * Purchase order detail with lines.
 *
 * <p>Fix notes: the schema column is {@code purchase_orders.
 * purchase_order_number} (not {@code po_number}), and
 * {@code purchase_order_lines} has no {@code line_total} column — the
 * line total is {@code quantity_ordered * unit_cost}, rounded HALF_UP
 * to cents per line exactly once (WoReportSupport money semantics) and
 * summed with a scalar aggregate over the LEFT JOIN so POs without
 * lines report 0.00. Shop isolation via {@code purchase_orders.shop_id};
 * optional {@code vendor} filter (400 on malformed input).
 */
@Component
public class ApPurchaseOrderReport implements ReportFamily {

    private final ReportService reports;

    public ApPurchaseOrderReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-po";
    }

    @Override
    public String reportName() {
        return "AP Purchase Order";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("poNumber", "PO #"),
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.date("expectedAt", "Expected"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.money("total", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());

        StringBuilder where = new StringBuilder(" WHERE po.shop_id = ?");
        where.append(idFilter(params, "vendor", "po.vendor_id", args));

        String baseQuery = """
                SELECT po.purchase_order_number AS poNumber,
                       v.name AS vendorName,
                       DATE(po.expected_at) AS expectedAt,
                       po.status,
                       COALESCE(SUM(ROUND(pol.quantity_ordered
                            * pol.unit_cost, 2)), 0) AS total
                FROM purchase_orders po
                JOIN vendors v ON v.vendor_id = po.vendor_id
                LEFT JOIN purchase_order_lines pol
                       ON pol.purchase_order_id = po.purchase_order_id
                """ + where + """

                 GROUP BY po.purchase_order_id
                 ORDER BY po.expected_at DESC
                """;

        String countQuery = """
                SELECT COUNT(*)
                FROM purchase_orders po
                JOIN vendors v ON v.vendor_id = po.vendor_id
                """ + where;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    /** Whitelisted numeric id filter; 400 on malformed input. */
    private static String idFilter(ReportService.ReportParams rp,
            String name, String sqlCol, List<Object> args) {
        Object v = rp.filters().get(name);
        if (v == null || v.toString().isBlank()) return "";
        long id;
        try {
            id = Long.parseLong(v.toString().trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "filter " + name + " must be numeric: " + v);
        }
        args.add(id);
        return " AND " + sqlCol + " = ?";
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPPurchaseOrder");
    }
}