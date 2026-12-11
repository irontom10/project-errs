package net.errs.internal.reports.system;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Appointment report: legacy rptAppointmentAll + rptAppointmentDates.
 * Lists appointments with customer and employee.
 *
 * <p>Fix notes: the previous build passed {@code params.from()}/
 * {@code params.to()} through {@link List#of}, which throws NPE on the
 * default (no-date) request — HTTP 500 with empty body. The date range
 * is now a dynamic clause shared verbatim by page and count queries
 * (placeholder counts always match). {@code appointments.starts_at} is
 * a DATETIME: whole-day inclusive range ({@code < to + 1 day}); display
 * date via {@code DATE()}. Shop isolation via {@code appointments.shop_id};
 * optional {@code employee} filter (numeric employee id, 400 on
 * malformed input).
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

        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());

        StringBuilder where = new StringBuilder(" WHERE a.shop_id = ?");
        where.append(idFilter(params, "employee",
                "a.assigned_employee_id", args));
        dateTimeRange(where, args, "a.starts_at", params.from(), params.to());

        String fromWhere = """
                 FROM appointments a
                 JOIN customers c ON c.customer_id = a.customer_id
                 LEFT JOIN employees e
                       ON e.employee_id = a.assigned_employee_id
                """ + where;

        String baseQuery = """
                SELECT DATE(a.starts_at) AS startsAt,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       CONCAT(COALESCE(e.first_name, ''), ' ',
                           COALESCE(e.last_name, '')) AS employee,
                       a.expected_minutes AS minutes,
                       a.status
                """ + fromWhere + """

                 ORDER BY a.starts_at
                """;

        String countQuery = "SELECT COUNT(*) " + fromWhere;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    /** Whitelisted numeric id filter; 400 on malformed input. */
    private static String idFilter(ReportService.ReportParams rp,
            String name, String sqlCol, List<Object> args) {
        Object v = rp.filters().get(name);
        if (v == null || v.toString().isBlank()) return "";
        long id;
        try {
            id = Long.parseLong(v.toString().trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "filter " + name + " must be numeric: " + v);
        }
        args.add(id);
        return " AND " + sqlCol + " = ?";
    }

    /** Whole-day inclusive range for DATETIME columns. */
    private static void dateTimeRange(StringBuilder where,
            List<Object> args, String col, LocalDate from, LocalDate to) {
        if (from != null) {
            where.append(" AND ").append(col).append(" >= ?");
            args.add(from);
        }
        if (to != null) {
            where.append(" AND ").append(col).append(" < ?");
            args.add(to.plusDays(1));
        }
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAppointmentAll", "rptAppointmentDates");
    }
}