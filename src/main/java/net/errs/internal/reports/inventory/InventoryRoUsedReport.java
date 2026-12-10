package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * RO Parts Used report: legacy rptInventoryROPartsUsed.
 *
 * <p>Parts consumed on work orders (repair orders) of the running shop:
 * sold price and cost extended per line. Usage date is
 * COALESCE(completed_at, received_at, created_at). Filters: part
 * (numeric id or exact part number), from/to (usage date range).
 */
@Component
public class InventoryRoUsedReport implements ReportFamily {

    private final ReportService reports;

    public InventoryRoUsedReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-ro-used";
    }

    @Override
    public String reportName() {
        return "RO Parts Used";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("usedOn", "Used On"),
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("quantity", "Qty"),
                ReportService.Column.money("unitPrice", "Unit Price"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("extPrice", "Ext Price"),
                ReportService.Column.money("extCost", "Ext Cost"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        String usedOnExpr =
                "COALESCE(wo.completed_at, wo.received_at, wo.created_at)";
        StringBuilder where = new StringBuilder(
                " WHERE wo.shop_id = ? AND wo.status <> 'void'");
        where.append(InvSql.dateClause(usedOnExpr, params.from(),
                params.to(), args));

        Object part = params.filters().get("part");
        if (part != null && !part.toString().isBlank()) {
            Long partId = InvSql.tryLong(part);
            if (partId != null) {
                args.add(partId);
                where.append(" AND wp.part_id = ?");
            } else {
                where.append(" AND p.part_number = ?");
                args.add(part.toString().trim());
            }
        }

        String baseQuery = """
                SELECT wo.work_order_number AS woNumber,
                       DATE(""" + usedOnExpr + """
                       ) AS usedOn,
                       COALESCE(p.part_number, '') AS partNumber,
                       wp.description,
                       wp.quantity,
                       wp.unit_price AS unitPrice,
                       COALESCE(wp.unit_cost, 0) AS unitCost,
                       wp.quantity * wp.unit_price AS extPrice,
                       wp.quantity * COALESCE(wp.unit_cost, 0) AS extCost
                FROM work_order_parts wp
                JOIN work_orders wo ON wo.work_order_id = wp.work_order_id
                LEFT JOIN parts p ON p.part_id = wp.part_id
                """ + where + " " + """
                ORDER BY usedOn, wo.work_order_number, wp.line_number
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryROPartsUsed");
    }
}