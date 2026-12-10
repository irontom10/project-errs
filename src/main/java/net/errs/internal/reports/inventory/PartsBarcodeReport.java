package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Parts Barcode/SKU report: legacy rptPartBarCodeSKU +
 * rptPartsBarCodeTag (tag variant consolidated).
 *
 * <p>Label feed per part: part number, SKU (barcode payload), category
 * and price-level-A retail. Filters: fromPart/toPart (part-number
 * range), category (name or code), q (part number/SKU search).
 */
@Component
public class PartsBarcodeReport implements ReportFamily {

    private final ReportService reports;

    public PartsBarcodeReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "parts-barcode";
    }

    @Override
    public String reportName() {
        return "Parts Barcode/SKU";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("sku", "SKU"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.text("categoryName", "Category"),
                ReportService.Column.money("priceA", "Price A"),
                ReportService.Column.number("active", "Active"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId); // priceA subquery
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        String fromPart = InvSql.str(params.filters().get("fromPart"));
        if (fromPart != null && !fromPart.isBlank()) {
            where.append(" AND p.part_number >= ?");
            args.add(fromPart.trim());
        }
        String toPart = InvSql.str(params.filters().get("toPart"));
        if (toPart != null && !toPart.isBlank()) {
            where.append(" AND p.part_number <= ?");
            args.add(toPart.trim());
        }
        String category = InvSql.str(params.filters().get("category"));
        if (category != null && !category.isBlank()) {
            where.append(" AND (pc.name = ? OR pc.category_code = ?)");
            args.add(category.trim());
            args.add(category.trim());
        }
        String q = InvSql.str(params.filters().get("q"));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (p.part_number LIKE ? OR p.sku LIKE ?)");
            args.add(like);
            args.add(like);
        }

        String baseQuery = """
                SELECT p.part_number AS partNumber,
                       COALESCE(p.sku, '') AS sku,
                       p.description,
                       """ + InvSql.categoryName() + """
AS categoryName,
                       COALESCE(""" + InvSql.priceA("p") + """
                       , 0)
                           AS priceA,
                       p.active
                FROM parts p
                LEFT JOIN part_categories pc
                  ON pc.category_id = p.category_id
                """ + where + " " + """
                ORDER BY p.part_number
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptPartBarCodeSKU", "rptPartsBarCodeTag");
    }
}