package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Parts Purchased report: legacy rptPartsPurchased.
 *
 * <p>Purchase-order lines of the running shop with vendor, ordered
 * quantity and extended cost at PO unit cost. Filters: vendor (numeric
 * id or name search), from/to (PO ordered date range), q (part number /
 * description search).
 */
@Component
public class PartsPurchasedReport implements ReportFamily {

    private final ReportService reports;

    public PartsPurchasedReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "parts-purchased";
    }

    @Override
    public String reportName() {
        return "Parts Purchased";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("poNumber", "PO #"),
                ReportService.Column.date("orderedOn", "Ordered"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("qtyOrdered", "Qty Ordered"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("extCost", "Extended Cost"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder where = new StringBuilder(" WHERE po.shop_id = ?");

        Object vendor = params.filters().get("vendor");
        if (vendor != null && !vendor.toString().isBlank()) {
            Long vendorId = InvSql.tryLong(vendor);
            if (vendorId != null) {
                args.add(vendorId);
                where.append(" AND po.vendor_id = ?");
            } else {
                where.append(" AND v.name LIKE ?");
                args.add("%" + vendor.toString().trim() + "%");
            }
        }
        where.append(InvSql.dateClause("po.ordered_at", params.from(),
                params.to(), args));
        String q = InvSql.str(params.filters().get("q"));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (COALESCE(p.part_number, '') LIKE ?"
                    + " OR pol.description LIKE ?)");
            args.add(like);
            args.add(like);
        }

        String baseQuery = """
                SELECT po.purchase_order_number AS poNumber,
                       DATE(po.ordered_at) AS orderedOn,
                       po.status,
                       COALESCE(v.name, '') AS vendorName,
                       COALESCE(p.part_number, '') AS partNumber,
                       pol.description,
                       pol.quantity_ordered AS qtyOrdered,
                       pol.unit_cost AS unitCost,
                       pol.quantity_ordered * pol.unit_cost AS extCost
                FROM purchase_order_lines pol
                JOIN purchase_orders po
                  ON po.purchase_order_id = pol.purchase_order_id
                JOIN vendors v ON v.vendor_id = po.vendor_id
                LEFT JOIN parts p ON p.part_id = pol.part_id
                """ + where + " " + """
                ORDER BY po.ordered_at, po.purchase_order_number,
                         pol.line_number
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptPartsPurchased");
    }
}