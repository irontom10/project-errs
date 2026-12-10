package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Parts Sold vs Retail report: legacy rptPartsSoldvsRetail.
 *
 * <p>Parts lines sold on work orders of the running shop: sold price
 * extended vs price-level-A retail extended, with margin. Filters:
 * part (numeric id or exact part number), from/to (usage date range).
 */
@Component
public class PartsSoldRetailReport implements ReportFamily {

    private final ReportService reports;

    public PartsSoldRetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "parts-sold-retail";
    }

    @Override
    public String reportName() {
        return "Parts Sold vs Retail";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("woDate", "WO Date"),
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("qtySold", "Qty Sold"),
                ReportService.Column.money("soldUnitPrice", "Sold Price"),
                ReportService.Column.money("retailPrice", "Retail Price"),
                ReportService.Column.money("extSold", "Ext Sold"),
                ReportService.Column.money("extRetail", "Ext Retail"),
                ReportService.Column.money("margin", "Margin"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order = SQL text order: priceA appears three times
        // in the SELECT list, then the shop id of the WO filter, then
        // date/part predicates.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);
        String woDateExpr =
                "COALESCE(wo.completed_at, wo.received_at, wo.created_at)";
        StringBuilder where = new StringBuilder(
                " WHERE wo.shop_id = ? AND wo.status <> 'void'");
        where.append(InvSql.dateClause(woDateExpr, params.from(),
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
                       DATE(""" + woDateExpr + """
                       ) AS woDate,
                       COALESCE(p.part_number, '') AS partNumber,
                       wp.description,
                       wp.quantity AS qtySold,
                       wp.unit_price AS soldUnitPrice,
                       COALESCE(""" + InvSql.priceA("p") + """
                       , 0)
                           AS retailPrice,
                       wp.quantity * wp.unit_price AS extSold,
                       wp.quantity * COALESCE(""" + InvSql.priceA("p")
                           + """
                           , 0) AS extRetail,
                       wp.quantity * (COALESCE(""" + InvSql.priceA("p")
                           + """
                           , 0) - wp.unit_price) AS margin
                FROM work_order_parts wp
                JOIN work_orders wo ON wo.work_order_id = wp.work_order_id
                LEFT JOIN parts p ON p.part_id = wp.part_id
                """ + where + " " + """
                ORDER BY woDate, wo.work_order_number, wp.line_number
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptPartsSoldvsRetail");
    }
}