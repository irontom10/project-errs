package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Detail report: legacy rptCustomerDetail + subreports (OCSSub, VehicleSub, WO, WOSub).
 * Detailed customer information with vehicles and WOs.
 */
@Component
public class CustomerDetailReport implements ReportFamily {

    private final ReportService reports;

    public CustomerDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-detail";
    }

    @Override
    public String reportName() {
        return "Customer Detail";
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
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last"),
                ReportService.Column.number("woCount", "WO Count"),
                ReportService.Column.money("totalSpent", "Total Spent")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        // work_orders/invoices are shop-owned: woCount and totalSpent
        // cover only this shop's work orders (customers is a global
        // table; invoices hang off work_orders, so scoping the WO join
        // scopes the invoices too). The count query carries the same
        // placeholder — executeReport shares one arg list.
        List<Object> args = List.of(
                reports.engines().engine().config().shopId());

        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       COALESCE(c.first_name, '') AS firstName,
                       COALESCE(c.last_name, '') AS lastName,
                       COUNT(DISTINCT w.work_order_id) AS woCount,
                       COALESCE(SUM(i.total_amount), 0) AS totalSpent
                FROM customers c
                LEFT JOIN work_orders w ON w.customer_id = c.customer_id
                    AND w.shop_id = ?
                LEFT JOIN invoices i ON i.work_order_id = w.work_order_id
                    AND i.status IN ('issued', 'paid')
                WHERE c.deleted_at IS NULL
                GROUP BY c.customer_id
                ORDER BY c.company_name, c.last_name
                """;
        
        String countQuery = """
                SELECT COUNT(*) FROM (
                    SELECT c.customer_id
                    FROM customers c
                    LEFT JOIN work_orders w ON w.customer_id = c.customer_id
                        AND w.shop_id = ?
                    WHERE c.deleted_at IS NULL
                    GROUP BY c.customer_id
                ) t
                """;
        
        return reports.executeReport(baseQuery, countQuery, args, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustomerDetail", "rptCustomerDetailOCSSub",
                "rptCustomerDetailVehicleSub", "rptCustomerDetailWO",
                "rptCustomerDetailWOSub");
    }
}