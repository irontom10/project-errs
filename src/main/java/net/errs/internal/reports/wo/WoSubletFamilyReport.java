package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * WO Sublet Family (wo-sublet-family): work orders that carry sublet
 * lines, with full per-WO totals. Consolidates rptWOSLCustomer,
 * rptWOSLLabor, rptWOSLParts and rptWOSLVehicle (kb/12-report-matrix;
 * the legacy SL worksheet subs are column sections of one row set).
 */
@Component
public class WoSubletFamilyReport extends WoReportSupport
        implements ReportFamily {

    public WoSubletFamilyReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-sublet-family";
    }

    @Override
    public String reportName() {
        return "WO Sublet Family";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("receivedDate", "Received"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.money("laborTotal", "Labor"),
                ReportService.Column.money("partsTotal", "Parts"),
                ReportService.Column.money("subletTotal", "Sublet"),
                ReportService.Column.money("grandTotal", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = woJoins() + "\n"
                + "WHERE w.shop_id = ?\n"
                + "  AND w.deleted_at IS NULL\n"
                + "  AND EXISTS (SELECT 1 FROM work_order_sublets ws\n"
                + "               WHERE ws.work_order_id = w.work_order_id)";
        fromWhere += dateTimeRange("w.received_at", params, args);
        fromWhere += filterEqId("customerId", "w.customer_id", params, args);
        String vendorId = filterVal(params, "vendorId");
        if (vendorId != null) {
            try {
                args.add(Long.parseLong(vendorId));
                fromWhere += " AND w.work_order_id IN (SELECT ws2.work_order_id"
                        + " FROM work_order_sublets ws2 WHERE ws2.vendor_id = ?)";
            } catch (NumberFormatException ignored) {
                // non-numeric vendor filter ignored
            }
        }

        String selectWo = """
                SELECT w.work_order_number AS woNumber,
                       DATE(w.received_at) AS receivedDate,
                """.stripTrailing() + "\n"
                + customerVehicle() + "\n"
                + woAmounts() + "\n"
                + fromWhere;

        String baseQuery = "SELECT t.*, t.laborTotal + t.partsTotal"
                + " + t.subletTotal AS grandTotal FROM (" + selectWo
                + ") t ORDER BY t.receivedDate DESC, t.woNumber";
        String countQuery = "SELECT COUNT(*) FROM (" + selectWo + ") t";
        String totalsQuery = "SELECT " + woAmountTotals()
                + " FROM (" + selectWo + ") t";

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptWOSLCustomer", "rptWOSLLabor", "rptWOSLParts",
                "rptWOSLVehicle");
    }
}
