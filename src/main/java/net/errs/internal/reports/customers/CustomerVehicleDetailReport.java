package net.errs.internal.reports.customers;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Vehicle Detail report: legacy rptCustomerDetailVehicleSub.
 * Customer vehicle detail with ownership history.
 */
@Component
public class CustomerVehicleDetailReport implements ReportFamily {

    private final ReportService reports;

    public CustomerVehicleDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-vehicle-detail";
    }

    @Override
    public String reportName() {
        return "Customer Vehicle Detail";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("unitNumber", "Unit #"),
                ReportService.Column.text("vin", "VIN"),
                ReportService.Column.text("make", "Make"),
                ReportService.Column.text("model", "Model")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       COALESCE(a.unit_number, '') AS unitNumber,
                       COALESCE(a.vin, '') AS vin,
                       COALESCE(a.manufacturer, '') AS make,
                       COALESCE(a.model, '') AS model
                FROM customers c
                JOIN asset_customer_links acl ON acl.customer_id = c.customer_id
                JOIN assets a ON a.asset_id = acl.asset_id
                WHERE c.deleted_at IS NULL
                  AND (acl.valid_until IS NULL OR acl.valid_until > CURDATE())
                ORDER BY c.company_name, a.unit_number
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM asset_customer_links acl
                JOIN customers c ON c.customer_id = acl.customer_id
                WHERE c.deleted_at IS NULL
                  AND (acl.valid_until IS NULL OR acl.valid_until > CURDATE())
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustomerDetailVehicleSub");
    }
}