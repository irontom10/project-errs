package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Appointment report: legacy rptAppointmentAll + rptAppointmentDates.
 * Lists appointments with customer and employee.
 */
@Component
public class AppointmentReport implements ReportFamily {

    private final ReportService reports;

    public AppointmentReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "appointments";
    }

    @Override
    public String reportName() {
        return "Appointments";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("startsAt", "Start"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("employee", "Employee"),
                ReportService.Column.number("minutes", "Minutes"),
                ReportService.Column.text("status", "Status")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT a.starts_at AS startsAt,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       CONCAT(COALESCE(e.first_name, ''), ' ', 
                           COALESCE(e.last_name, '')) AS employee,
                       a.expected_minutes AS minutes,
                       a.status
                FROM appointments a
                JOIN customers c ON c.customer_id = a.customer_id
                LEFT JOIN employees e ON e.employee_id = a.assigned_employee_id
                WHERE a.shop_id = ?
                  AND (? IS NULL OR a.starts_at >= ?)
                  AND (? IS NULL OR a.starts_at <= ?)
                ORDER BY a.starts_at
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM appointments a
                WHERE a.shop_id = ?
                  AND (? IS NULL OR a.starts_at >= ?)
                  AND (? IS NULL OR a.starts_at <= ?)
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
        return List.of("rptAppointmentAll", "rptAppointmentDates");
    }
}