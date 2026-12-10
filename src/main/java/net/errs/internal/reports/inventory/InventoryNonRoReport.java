package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Non-RO Parts Used report: legacy rptInventoryNonROPartsUsed.
 *
 * <p>Shop-scoped inventory issues that are NOT tied to a work-order part
 * line (internal use / shop supplies / adjustments out): negative
 * movements with {@code work_order_part_id IS NULL}. Filters: from/to
 * (movement date range), q (part number search).
 */
@Component
public class InventoryNonRoReport implements ReportFamily {

    private final ReportService reports;

    public InventoryNonRoReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-nonro";
    }

    @Override
    public String reportName() {
        return "Non-RO Parts Used";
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
                ReportService.Column.money("extendedCost", "Extended Cost"),
                ReportService.Column.text("reference", "Reference"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder where = new StringBuilder(
                " WHERE sl.shop_id = ?"
                + " AND im.quantity_change < 0"
                + " AND im.work_order_part_id IS NULL");
        where.append(InvSql.dateClause("im.occurred_at", params.from(),
                params.to(), args));
        String q = InvSql.str(params.filters().get("q"));
        where.append(InvSql.searchClause("p.part_number", q, args));

        String baseQuery = """
                SELECT DATE(im.occurred_at) AS occurredOn,
                       p.part_number AS partNumber,
                       sl.code AS locationCode,
                       im.movement_kind AS movementKind,
                       im.quantity_change AS quantityChange,
                       COALESCE(im.unit_cost, 0) AS unitCost,
                       ABS(im.quantity_change)
                         * COALESCE(im.unit_cost, 0) AS extendedCost,
                       COALESCE(im.reference, '') AS reference
                FROM inventory_movements im
                JOIN stock_locations sl
                  ON sl.stock_location_id = im.stock_location_id
                JOIN parts p ON p.part_id = im.part_id
                """ + where + " " + """
                ORDER BY im.occurred_at, im.movement_id
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryNonROPartsUsed");
    }
}