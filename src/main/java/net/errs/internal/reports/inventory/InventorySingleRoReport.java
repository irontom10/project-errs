package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Single-RO Part History report: legacy rptInventorySingleROPartHist.
 *
 * <p>One part on one work order: the part line plus its linked
 * inventory movements (consumption and any reversals). Requires filters:
 * {@code part} (numeric id or exact part number) and {@code wo} (numeric
 * id or work-order number); missing filters raise Validation (400).
 */
@Component
public class InventorySingleRoReport implements ReportFamily {

    private final ReportService reports;

    public InventorySingleRoReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-single-ro";
    }

    @Override
    public String reportName() {
        return "Single-RO Part History";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.number("lineNumber", "Line"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("quantity", "Qty"),
                ReportService.Column.money("unitPrice", "Unit Price"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("extPrice", "Ext Price"),
                ReportService.Column.money("extCost", "Ext Cost"),
                ReportService.Column.date("occurredOn", "Movement Date"),
                ReportService.Column.text("movementKind", "Kind"),
                ReportService.Column.number("quantityChange", "Movement Qty"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        Object part = params.filters().get("part");
        Object wo = params.filters().get("wo");
        if (part == null || part.toString().isBlank()
                || wo == null || wo.toString().isBlank()) {
            throw new ErrsException.Validation(
                    "inventory-single-ro requires filters 'part' and 'wo'");
        }

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder where = new StringBuilder(" WHERE wo.shop_id = ?");

        Long woId = InvSql.tryLong(wo);
        if (woId != null) {
            args.add(woId);
            where.append(" AND wo.work_order_id = ?");
        } else {
            where.append(" AND wo.work_order_number = ?");
            args.add(wo.toString().trim());
        }

        Long partId = InvSql.tryLong(part);
        if (partId != null) {
            args.add(partId);
            where.append(" AND wp.part_id = ?");
        } else {
            where.append(" AND p.part_number = ?");
            args.add(part.toString().trim());
        }

        String baseQuery = """
                SELECT wp.line_number AS lineNumber,
                       wp.description,
                       wp.quantity,
                       wp.unit_price AS unitPrice,
                       COALESCE(wp.unit_cost, 0) AS unitCost,
                       wp.quantity * wp.unit_price AS extPrice,
                       wp.quantity * COALESCE(wp.unit_cost, 0) AS extCost,
                       DATE(im.occurred_at) AS occurredOn,
                       im.movement_kind AS movementKind,
                       im.quantity_change AS quantityChange
                FROM work_order_parts wp
                JOIN work_orders wo ON wo.work_order_id = wp.work_order_id
                LEFT JOIN parts p ON p.part_id = wp.part_id
                LEFT JOIN inventory_movements im
                  ON im.work_order_part_id = wp.work_order_part_id
                """ + where + " " + """
                ORDER BY wp.line_number, im.movement_id
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventorySingleROPartHist");
    }
}