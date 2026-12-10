package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Complete Inventory List report: legacy rptCompleteInventoryList +
 * rptCompleteInventoryListall (the "all" variant is consolidated via
 * filter scope=all).
 *
 * <p>Lists parts with shop-scoped derived on-hand (movement summation),
 * latest known unit cost, and extended value. scope=stock (default)
 * limits rows to parts with movements in the shop's stock locations;
 * scope=all lists the full catalog (legacy "all variant").
 */
@Component
public class CompleteInventoryListReport implements ReportFamily {

    private final ReportService reports;

    public CompleteInventoryListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-complete-list";
    }

    @Override
    public String reportName() {
        return "Complete Inventory List";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("onHand", "On Hand"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("totalValue", "Total Value"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String scope = String.valueOf(
                params.filters().getOrDefault("scope", "stock"));

        // Parameter order matches SQL text order: on-hand subquery,
        // cost subquery, then WHERE predicates.
        List<Object> args = new ArrayList<>();
        // on-hand and cost subqueries each consume one shop id first.
        args.add(shopId);
        args.add(shopId);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (!"all".equalsIgnoreCase(scope)) {
            args.add(shopId);
            where.append(" AND ").append(InvSql.hasShopMovements("p"));
        }
        where.append(InvSql.searchClause("p.description",
                InvSql.str(params.filters().get("q")), args));

        String baseQuery = """
                SELECT base.partNumber, base.description, base.onHand,
                       base.unitCost, base.onHand * base.unitCost AS totalValue
                FROM (
                    SELECT p.part_number AS partNumber,
                           p.description,
                """ + InvSql.onHand("p") + """
                           AS onHand,
                           COALESCE(""" + InvSql.lastCost("p") + """
                           , 0)
                           AS unitCost
                    FROM parts p
                """ + where + " " + """
                ) base
                ORDER BY base.partNumber
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCompleteInventoryList", "rptCompleteInventoryListall");
    }
}