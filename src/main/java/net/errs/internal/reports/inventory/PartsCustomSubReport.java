package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Parts Custom/Sub report: legacy rptPartsSubCustom +
 * rptPartsSubCustomNoHaz (no-haz variant consolidated via the
 * {@code hazmat} filter).
 *
 * <p>Work-order part lines supplied by a vendor or linked to a labor
 * line (custom/vendor-supplied work): sold extended, hazardous charge
 * and labor linkage. Filters: hazmat=no (exclude lines with a hazardous
 * charge), from/to (usage date range), q (part number/description).
 */
@Component
public class PartsCustomSubReport implements ReportFamily {

    private final ReportService reports;

    public PartsCustomSubReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "parts-custom-sub";
    }

    @Override
    public String reportName() {
        return "Parts Custom/Sub";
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
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.number("quantity", "Qty"),
                ReportService.Column.money("unitPrice", "Unit Price"),
                ReportService.Column.money("extPrice", "Ext Price"),
                ReportService.Column.money("hazardousCharge", "Haz Charge"),
                ReportService.Column.number("linkedLabor", "Linked Labor"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        String woDateExpr =
                "COALESCE(wo.completed_at, wo.received_at, wo.created_at)";
        StringBuilder where = new StringBuilder(
                " WHERE wo.shop_id = ? AND wo.status <> 'void'"
                + " AND (wp.vendor_id IS NOT NULL"
                + "      OR wp.work_order_labor_id IS NOT NULL)");
        String hazmat = String.valueOf(
                params.filters().getOrDefault("hazmat", ""))
                .trim().toLowerCase();
        if ("no".equals(hazmat) || "nohaz".equals(hazmat)) {
            where.append(" AND wp.hazardous_charge = 0");
        }
        where.append(InvSql.dateClause(woDateExpr, params.from(),
                params.to(), args));
        String q = InvSql.str(params.filters().get("q"));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (COALESCE(p.part_number, '') LIKE ?"
                    + " OR wp.description LIKE ?)");
            args.add(like);
            args.add(like);
        }

        String baseQuery = """
                SELECT wo.work_order_number AS woNumber,
                       DATE(""" + woDateExpr + """
                       ) AS woDate,
                       COALESCE(p.part_number, '') AS partNumber,
                       wp.description,
                       COALESCE(v.name, '') AS vendorName,
                       wp.quantity,
                       wp.unit_price AS unitPrice,
                       wp.quantity * wp.unit_price AS extPrice,
                       wp.hazardous_charge AS hazardousCharge,
                       CASE WHEN wp.work_order_labor_id IS NOT NULL
                            THEN 1 ELSE 0 END AS linkedLabor
                FROM work_order_parts wp
                JOIN work_orders wo ON wo.work_order_id = wp.work_order_id
                LEFT JOIN parts p ON p.part_id = wp.part_id
                LEFT JOIN vendors v ON v.vendor_id = wp.vendor_id
                """ + where + " " + """
                ORDER BY woDate, wo.work_order_number, wp.line_number
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptPartsSubCustom", "rptPartsSubCustomNoHaz");
    }
}