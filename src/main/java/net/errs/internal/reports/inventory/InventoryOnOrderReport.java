package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Inventory On-Order report: legacy rptInventoryOnOrder +
 * rptInventoryPartsOnOrder (variant consolidated).
 *
 * <p>Open purchase-order lines of the running shop (statuses
 * draft/ordered/partial): ordered, received (receipt movements linked to
 * the line) and open quantities plus open value at PO cost. Filters:
 * vendor (numeric id or name search), part (numeric id or part number),
 * from/to (PO ordered date range).
 */
@Component
public class InventoryOnOrderReport implements ReportFamily {

    private final ReportService reports;

    public InventoryOnOrderReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-onorder";
    }

    @Override
    public String reportName() {
        return "Inventory On Order";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("poNumber", "PO #"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.date("orderedOn", "Ordered"),
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("qtyOrdered", "Qty Ordered"),
                ReportService.Column.number("qtyReceived", "Qty Received"),
                ReportService.Column.number("qtyOpen", "Qty Open"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("openValue", "Open Value"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder where = new StringBuilder(
                " WHERE po.shop_id = ?"
                + " AND po.status IN ('draft', 'ordered', 'partial')");
        where.append(InvSql.dateClause("po.ordered_at", params.from(),
                params.to(), args));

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
        Object part = params.filters().get("part");
        if (part != null && !part.toString().isBlank()) {
            Long partId = InvSql.tryLong(part);
            if (partId != null) {
                args.add(partId);
                where.append(" AND pol.part_id = ?");
            } else {
                where.append(" AND p.part_number = ?");
                args.add(part.toString().trim());
            }
        }

        String baseQuery = """
                SELECT po.purchase_order_number AS poNumber, po.status,
                       DATE(po.ordered_at) AS orderedOn,
                       COALESCE(v.name, '') AS vendorName,
                       COALESCE(p.part_number, '') AS partNumber,
                       pol.description,
                       pol.quantity_ordered AS qtyOrdered,
                       COALESCE(rc.received, 0) AS qtyReceived,
                       pol.quantity_ordered - COALESCE(rc.received, 0)
                           AS qtyOpen,
                       pol.unit_cost AS unitCost,
                       (pol.quantity_ordered - COALESCE(rc.received, 0))
                         * pol.unit_cost AS openValue
                FROM purchase_order_lines pol
                JOIN purchase_orders po
                  ON po.purchase_order_id = pol.purchase_order_id
                JOIN vendors v ON v.vendor_id = po.vendor_id
                LEFT JOIN parts p ON p.part_id = pol.part_id
                LEFT JOIN (SELECT purchase_order_line_id,
                                  SUM(quantity_change) AS received
                           FROM inventory_movements
                           WHERE movement_kind = 'receipt'
                           GROUP BY purchase_order_line_id) rc
                  ON rc.purchase_order_line_id = pol.purchase_order_line_id
                """ + where + " " + """
                ORDER BY po.ordered_at, po.purchase_order_number,
                         pol.line_number
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryOnOrder", "rptInventoryPartsOnOrder");
    }
}