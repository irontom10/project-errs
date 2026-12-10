package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Core Usage report: legacy rptCoreUsageDetail +
 * rptCoreUsageDetailVendor (vendor variant consolidated as the
 * {@code vendor} filter).
 *
 * <p>Core charges billed on work-order part lines: per-line core charge,
 * extended core (quantity x core charge) and the supplying vendor.
 * Filters: vendor (numeric vendor id or vendor-name search), from/to
 * (work-order date range).
 */
@Component
public class CoreUsageReport implements ReportFamily {

    private final ReportService reports;

    public CoreUsageReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "core-usage";
    }

    @Override
    public String reportName() {
        return "Core Usage";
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
                ReportService.Column.money("coreCharge", "Core Charge"),
                ReportService.Column.money("extendedCore", "Extended Core"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);

        String woDateExpr =
                "COALESCE(wo.completed_at, wo.received_at, wo.created_at)";
        StringBuilder where = new StringBuilder(" WHERE wo.shop_id = ?"
                + " AND wo.status <> 'void'"
                + " AND wp.core_charge > 0");
        where.append(InvSql.dateClause(woDateExpr, params.from(),
                params.to(), args));

        Object vendor = params.filters().get("vendor");
        if (vendor != null && !vendor.toString().isBlank()) {
            Long vendorId = InvSql.tryLong(vendor);
            if (vendorId != null) {
                args.add(vendorId);
                where.append(" AND wp.vendor_id = ?");
            } else {
                where.append(" AND v.name LIKE ?");
                args.add("%" + vendor.toString().trim() + "%");
            }
        }

        String baseQuery = """
                SELECT wo.work_order_number AS woNumber,
                       DATE(""" + woDateExpr + """
                       ) AS woDate,
                       COALESCE(p.part_number, '') AS partNumber,
                       wp.description,
                       COALESCE(v.name, '') AS vendorName,
                       wp.quantity,
                       wp.core_charge AS coreCharge,
                       wp.quantity * wp.core_charge AS extendedCore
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
        return List.of("rptCoreUsageDetail", "rptCoreUsageDetailVendor");
    }
}