package net.errs.internal.reports.customers;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer History report: legacy rptCustHistory.
 * Customer service history with WOs and invoices.
 */
@Component
public class CustomerHistoryReport implements ReportFamily {

    private final ReportService reports;

    public CustomerHistoryReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "cust-history";
    }

    @Override
    public String reportName() {
        return "Customer History";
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
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("woDate", "WO Date"),
                ReportService.Column.money("woTotal", "WO Total"),
                ReportService.Column.text("status", "Status")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        List<Object> args = new java.util.ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        String where = " FROM customers c"
                + " JOIN work_orders w ON w.customer_id = c.customer_id"
                + " WHERE c.deleted_at IS NULL AND w.deleted_at IS NULL"
                + " AND w.shop_id = ?";
        Object customer = params.filters().get("customerId");
        if (customer != null && !customer.toString().isBlank()) {
            try {
                long id = Long.parseLong(customer.toString().trim());
                if (id < 1) throw new NumberFormatException();
                args.add(id);
                where += " AND c.customer_id = ?";
            } catch (NumberFormatException ex) {
                throw new net.errs.engine.ErrsException.Validation(
                        "customerId must be a positive numeric ID");
            }
        }
        if (params.from() != null) {
            where += " AND w.created_at >= ?";
            args.add(params.from());
        }
        if (params.to() != null) {
            where += " AND w.created_at < ?";
            args.add(params.to().plusDays(1));
        }
        // One history row per work order. A voided prior invoice must not
        // duplicate the work order after a reclose.
        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       w.work_order_number AS woNumber,
                       w.created_at AS woDate,
                       COALESCE((SELECT i.total_amount FROM invoices i
                         WHERE i.work_order_id = w.work_order_id
                           AND i.shop_id = w.shop_id AND i.status <> 'void'
                         ORDER BY i.invoice_id DESC LIMIT 1), 0) AS woTotal,
                       w.status
                """ + where
                + " ORDER BY w.created_at DESC, w.work_order_id DESC";
        String countQuery = "SELECT COUNT(*)" + where;
        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustHistory");
    }
}