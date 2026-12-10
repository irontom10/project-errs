package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Non-Tax report: legacy rptNonTaxReport and variants
 * rptNonTaxReport-new, rptNonTaxReport-Orig,
 * rptNonTaxReportLaborAndParts, rptNonTaxReportShopSupplies
 * (all consolidated; variants map to the {@code scope} filter).
 *
 * <p>Per work order (running shop, optional date range): non-taxable
 * parts totals, non-taxable labor totals and non-taxable fee/charge
 * totals (work_order_charges). scope filter: all (default), parts,
 * labor, supplies — narrows which component qualifies a work order for
 * the report (legacy variant semantics).
 */
@Component
public class NonTaxReport implements ReportFamily {

    private final ReportService reports;

    public NonTaxReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "non-tax";
    }

    @Override
    public String reportName() {
        return "Non-Tax";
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
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.money("nonTaxParts", "Non-Tax Parts"),
                ReportService.Column.money("nonTaxLabor", "Non-Tax Labor"),
                ReportService.Column.money("nonTaxCharges",
                        "Non-Tax Charges"),
                ReportService.Column.money("nonTaxTotal", "Non-Tax Total"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String scope = String.valueOf(
                params.filters().getOrDefault("scope", "all"))
                .trim().toLowerCase();
        if (!"parts".equals(scope) && !"labor".equals(scope)
                && !"supplies".equals(scope)) {
            scope = "all";
        }

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        String woDateExpr =
                "COALESCE(wo.completed_at, wo.received_at, wo.created_at)";
        StringBuilder where = new StringBuilder(
                " WHERE wo.shop_id = ? AND wo.status <> 'void'");
        where.append(InvSql.dateClause(woDateExpr, params.from(),
                params.to(), args));
        String q = InvSql.str(params.filters().get("q"));
        where.append(InvSql.searchClause("wo.work_order_number", q, args));

        // Scoped components: the selected scope keeps its expression and
        // contributes its HAVING condition; the others collapse to 0.
        String partsExpr =
                "(SELECT COALESCE(SUM(wp.quantity * wp.unit_price), 0)"
                + " FROM work_order_parts wp"
                + " WHERE wp.work_order_id = wo.work_order_id"
                + " AND wp.taxable = 0)";
        String laborExpr =
                "(SELECT COALESCE(SUM(COALESCE(wl.actual_hours,"
                + " wl.estimated_hours, 0) * wl.hourly_rate), 0)"
                + " FROM work_order_labor wl"
                + " WHERE wl.work_order_id = wo.work_order_id"
                + " AND wl.taxable = 0)";
        String chargesExpr =
                "(SELECT COALESCE(SUM(wc.amount), 0)"
                + " FROM work_order_charges wc"
                + " WHERE wc.work_order_id = wo.work_order_id"
                + " AND wc.taxable = 0)";
        List<String> conditions = new ArrayList<>();
        if ("all".equals(scope) || "parts".equals(scope)) {
            conditions.add("nonTaxParts > 0");
        } else {
            partsExpr = "0";
        }
        if ("all".equals(scope) || "labor".equals(scope)) {
            conditions.add("nonTaxLabor > 0");
        } else {
            laborExpr = "0";
        }
        if ("all".equals(scope) || "supplies".equals(scope)) {
            conditions.add("nonTaxCharges > 0");
        } else {
            chargesExpr = "0";
        }
        String having = conditions.isEmpty()
                ? ""
                : " HAVING " + String.join(" OR ", conditions);

        String baseQuery = "SELECT wo.work_order_number AS woNumber,"
                + " DATE(" + woDateExpr + ") AS woDate,"
                + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                + " COALESCE(c.first_name, ''), ' ',"
                + " COALESCE(c.last_name, ''))) AS customer,"
                + " " + partsExpr + " AS nonTaxParts,"
                + " " + laborExpr + " AS nonTaxLabor,"
                + " " + chargesExpr + " AS nonTaxCharges,"
                + " " + partsExpr + " + " + laborExpr + " + "
                + chargesExpr + " AS nonTaxTotal"
                + " FROM work_orders wo"
                + " JOIN customers c ON c.customer_id = wo.customer_id"
                + where
                + " GROUP BY wo.work_order_id"
                + having
                + " ORDER BY woDate, wo.work_order_number";

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptNonTaxReport", "rptNonTaxReport-new",
                "rptNonTaxReport-Orig", "rptNonTaxReportLaborAndParts",
                "rptNonTaxReportShopSupplies");
    }
}