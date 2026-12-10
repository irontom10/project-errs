package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Inventory Part History report: legacy rptInventoryPartHistory.
 *
 * <p>Shop-scoped inventory movement ledger (receipts, sales, returns,
 * transfers, adjustments, counts, reversals). Filters: part (numeric id
 * or exact part number), from/to (movement date range), q (WO number /
 * reference search).
 */
@Component
public class InventoryPartHistoryReport implements ReportFamily {

    private final ReportService reports;

    public InventoryPartHistoryReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-part-history";
    }

    @Override
    public String reportName() {
        return "Inventory Part History";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("occurredOn", "Date"),
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("locationCode", "Location"),
                ReportService.Column.text("movementKind", "Kind"),
                ReportService.Column.number("quantityChange", "Qty"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.text("reference", "Reference"),
                ReportService.Column.text("woNumber", "WO #"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder where = new StringBuilder(" WHERE sl.shop_id = ?");
        where.append(InvSql.dateClause("im.occurred_at", params.from(),
                params.to(), args));

        Object part = params.filters().get("part");
        if (part != null && !part.toString().isBlank()) {
            Long partId = InvSql.tryLong(part);
            if (partId != null) {
                args.add(partId);
                where.append(" AND im.part_id = ?");
            } else {
                where.append(" AND p.part_number = ?");
                args.add(part.toString().trim());
            }
        }
        String q = InvSql.str(params.filters().get("q"));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (COALESCE(im.reference, '') LIKE ?"
                    + " OR COALESCE(wo.work_order_number, '') LIKE ?)");
            args.add(like);
            args.add(like);
        }

        String baseQuery = """
                SELECT DATE(im.occurred_at) AS occurredOn,
                       p.part_number AS partNumber,
                       sl.code AS locationCode,
                       im.movement_kind AS movementKind,
                       im.quantity_change AS quantityChange,
                       COALESCE(im.unit_cost, 0) AS unitCost,
                       COALESCE(im.reference, '') AS reference,
                       COALESCE(wo.work_order_number, '') AS woNumber
                FROM inventory_movements im
                JOIN stock_locations sl
                  ON sl.stock_location_id = im.stock_location_id
                JOIN parts p ON p.part_id = im.part_id
                LEFT JOIN work_order_parts wop
                  ON wop.work_order_part_id = im.work_order_part_id
                LEFT JOIN work_orders wo
                  ON wo.work_order_id = wop.work_order_id
                """ + where + " " + """
                ORDER BY im.occurred_at, im.movement_id
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryPartHistory");
    }
}