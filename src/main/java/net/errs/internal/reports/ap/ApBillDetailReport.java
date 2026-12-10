package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Bill Detail report: legacy rptAPDetail (already implemented, this is 
 * a variant with bill line details).
 */
@Component
public class ApBillDetailReport implements ReportFamily {

    private final ReportService reports;

    public ApBillDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-bill-detail";
    }

    @Override
    public String reportName() {
        return "AP Bill Detail";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.text("billNumber", "Bill #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("quantity", "Qty"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("lineTotal", "Line Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT v.name AS vendorName,
                       vb.vendor_invoice_number AS billNumber,
                       vbl.description AS description,
                       vbl.quantity AS quantity,
                       vbl.unit_cost AS unitCost,
                       vbl.line_total AS lineTotal
                FROM vendor_bill_lines vbl
                JOIN vendor_bills vb ON vb.vendor_bill_id = vbl.vendor_bill_id
                JOIN vendors v ON v.vendor_id = vb.vendor_id
                WHERE vb.shop_id = ?
                  AND (? IS NULL OR vb.bill_date >= ?)
                  AND (? IS NULL OR vb.bill_date <= ?)
                ORDER BY vb.bill_date DESC, vbl.line_number
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM vendor_bill_lines vbl
                JOIN vendor_bills vb ON vb.vendor_bill_id = vbl.vendor_bill_id
                WHERE vb.shop_id = ?
                  AND (? IS NULL OR vb.bill_date >= ?)
                  AND (? IS NULL OR vb.bill_date <= ?)
                """;
        
        List<Object> paramsList = List.of(
                reports.engines().engine().config().shopId(),
                params.from(), params.from(),
                params.to(), params.to());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPDetail");
    }
}