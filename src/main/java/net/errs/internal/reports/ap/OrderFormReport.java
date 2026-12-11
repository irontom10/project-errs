package net.errs.internal.reports.ap;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Order Form report: legacy rptOrderForm (report matrix row, AP
 * category; matrix tables vendors, purchase_orders,
 * purchase_order_lines; filters vendor + PO).
 *
 * <p>Purchase order form lines for the running shop: each open PO
 * (draft/ordered/partial) prints as vendor header + line detail.
 * {@code vendor} filter: numeric vendor id or vendor-name search;
 * {@code po} filter: numeric PO id or PO number. Shop isolation via
 * purchase_orders.shop_id.
 */
@Component
public class OrderFormReport implements ReportFamily {

    private final ReportService reports;

    public OrderFormReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "order-form";
    }

    @Override
    public String reportName() {
        return "Order Form";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("poNumber", "PO Number"),
                ReportService.Column.date("orderedOn", "Ordered"),
                ReportService.Column.date("expectedOn", "Expected"),
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.number("lineNumber", "Line"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("quantityOrdered", "Qty"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("lineTotal", "Line Total"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        Object vendor = params.filters().get("vendor");
        Object po = params.filters().get("po");

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder where = new StringBuilder(
                " WHERE po.shop_id = ? AND po.status IN"
                + " ('draft', 'ordered', 'partial')");

        String vs = trim(vendor);
        if (vs != null) {
            Long vendorId = tryLong(vs);
            if (vendorId != null) {
                args.add(vendorId);
                where.append(" AND po.vendor_id = ?");
            } else {
                args.add("%" + vs + "%");
                where.append(" AND v.name LIKE ?");
            }
        }

        String ps = trim(po);
        if (ps != null) {
            Long poId = tryLong(ps);
            if (poId != null) {
                args.add(poId);
                where.append(" AND po.purchase_order_id = ?");
            } else {
                args.add(ps);
                where.append(" AND po.purchase_order_number = ?");
            }
        }

        String baseQuery = """
                SELECT po.purchase_order_number AS poNumber,
                       DATE(po.ordered_at) AS orderedOn,
                       DATE(po.expected_at) AS expectedOn,
                       v.name AS vendorName,
                       pol.line_number AS lineNumber,
                       pol.description AS description,
                       pol.quantity_ordered AS quantityOrdered,
                       pol.unit_cost AS unitCost,
                       pol.quantity_ordered * pol.unit_cost AS lineTotal
                FROM purchase_orders po
                JOIN vendors v ON v.vendor_id = po.vendor_id
                JOIN purchase_order_lines pol
                  ON pol.purchase_order_id = po.purchase_order_id"""
                + where + """
                
                ORDER BY po.purchase_order_id, pol.line_number
                """;

        return reports.executeReport(baseQuery,
                "SELECT COUNT(*) FROM (" + baseQuery + ") report_count",
                args, params, columns());
    }

    private static String trim(Object v) {
        if (v == null) return null;
        String s = v.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private static Long tryLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptOrderForm");
    }
}