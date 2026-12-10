package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Profit/Loss Groups report: legacy rptPLGroups and its consolidated
 * variants rptPLGroupsAll, rptPLGroupsLaborSub, rptPLgroupsLaborSubAll,
 * rptPLGroupsLaborSubAllTotals, rptPLGroupsPartsSub,
 * rptPLGroupsPartsSubAll, rptPLGroupsPartsSubAllTotals and the
 * shop-specific "Santa Ana Diesel PL" template.
 *
 * <p>Completed work orders (wo.completed_at in range, running shop)
 * grouped by part category (PARTS rows: revenue at sold price, cost at
 * line unit cost, margin) and by labor code (LABOR rows: revenue at
 * hours x rate; no per-line labor cost exists in the schema, so labor
 * cost/margin carry revenue only). scope filter: all (default, both
 * sections), parts (legacy PartsSub variants), labor (legacy LaborSub
 * variants); group filter narrows to one category/labor code.
 */
@Component
public class PlGroupsReport implements ReportFamily {

    private final ReportService reports;

    public PlGroupsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "pl-groups";
    }

    @Override
    public String reportName() {
        return "PL Groups";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("groupKind", "Kind"),
                ReportService.Column.text("groupCode", "Code"),
                ReportService.Column.text("groupName", "Group"),
                ReportService.Column.money("revenue", "Revenue"),
                ReportService.Column.money("cost", "Cost"),
                ReportService.Column.money("margin", "Margin"),
                ReportService.Column.number("lineCount", "Lines"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String scope = String.valueOf(
                params.filters().getOrDefault("scope", "all"))
                .trim().toLowerCase();
        if (!"parts".equals(scope) && !"labor".equals(scope)) {
            scope = "all";
        }
        String group = InvSql.str(params.filters().get("group"));

        // Each branch consumes one shop id plus its date/group filters;
        // only branches present in the final union add parameters.
        List<Object> args = new ArrayList<>();
        String union;
        if ("labor".equals(scope)) {
            args.add(shopId);
            union = laborBranchSql(branchWhere(args, params, group,
                    "lc.code", "lc.title"));
        } else if ("parts".equals(scope)) {
            args.add(shopId);
            union = partsBranchSql(branchWhere(args, params, group,
                    "pc.category_code", "pc.name"));
        } else {
            args.add(shopId);
            StringBuilder partsWhere = branchWhere(args, params, group,
                    "pc.category_code", "pc.name");
            args.add(shopId);
            StringBuilder laborWhere = branchWhere(args, params, group,
                    "lc.code", "lc.title");
            union = partsBranchSql(partsWhere)
                    + "\nUNION ALL\n" + laborBranchSql(laborWhere);
        }

        String baseQuery = union + "\nORDER BY groupKind, groupName";

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    /**
     * WHERE clause of one branch. The caller appends the matching shop
     * id parameter BEFORE calling this; date/group parameters follow.
     */
    private StringBuilder branchWhere(List<Object> args,
            ReportService.ReportParams params, String group,
            String codeCol, String nameCol) {
        StringBuilder where = new StringBuilder(
                " WHERE wo.shop_id = ? AND wo.completed_at IS NOT NULL");
        where.append(InvSql.dateClause("wo.completed_at",
                params.from(), params.to(), args));
        if (group != null && !group.isBlank()) {
            where.append(" AND (").append(codeCol).append(" = ? OR ")
                    .append(nameCol).append(" = ?)");
            args.add(group.trim());
            args.add(group.trim());
        }
        return where;
    }

    private String partsBranchSql(StringBuilder partsWhere) {
        return """
                SELECT 'PARTS' AS groupKind,
                       COALESCE(pc.category_code, '') AS groupCode,
                       COALESCE(pc.name, 'Uncategorized') AS groupName,
                       COALESCE(SUM(wp.quantity * wp.unit_price), 0)
                           AS revenue,
                       COALESCE(SUM(wp.quantity * COALESCE(wp.unit_cost, 0)),
                                0) AS cost,
                       COALESCE(SUM(wp.quantity * wp.unit_price), 0)
                       - COALESCE(SUM(wp.quantity
                           * COALESCE(wp.unit_cost, 0)), 0) AS margin,
                       COUNT(wp.work_order_part_id) AS lineCount
                FROM work_order_parts wp
                JOIN work_orders wo
                  ON wo.work_order_id = wp.work_order_id
                LEFT JOIN parts p ON p.part_id = wp.part_id
                LEFT JOIN part_categories pc
                  ON pc.category_id = p.category_id
                """ + partsWhere + " " + """
                GROUP BY p.category_id
                """;
    }

    private String laborBranchSql(StringBuilder laborWhere) {
        return """
                SELECT 'LABOR' AS groupKind,
                       COALESCE(lc.code, '') AS groupCode,
                       COALESCE(lc.title, 'Uncoded') AS groupName,
                       COALESCE(SUM(COALESCE(wl.actual_hours,
                           wl.estimated_hours, 0) * wl.hourly_rate),
                           0) AS revenue,
                       0 AS cost,
                       COALESCE(SUM(COALESCE(wl.actual_hours,
                           wl.estimated_hours, 0) * wl.hourly_rate),
                           0) AS margin,
                       COUNT(wl.work_order_labor_id) AS lineCount
                FROM work_order_labor wl
                JOIN work_orders wo
                  ON wo.work_order_id = wl.work_order_id
                LEFT JOIN labor_codes lc
                  ON lc.labor_code_id = wl.labor_code_id
                """ + laborWhere + " " + """
                GROUP BY wl.labor_code_id
                """;
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptPLGroups", "rptPLGroupsAll",
                "rptPLGroupsLaborSub", "rptPLgroupsLaborSubAll",
                "rptPLGroupsLaborSubAllTotals", "rptPLGroupsPartsSub",
                "rptPLGroupsPartsSubAll", "rptPLGroupsPartsSubAllTotals",
                "Santa Ana Diesel PL");
    }
}