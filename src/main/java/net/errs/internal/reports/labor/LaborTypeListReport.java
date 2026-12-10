package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Labor type list: legacy rptLaborTypeList. Every labor code with its
 * default hours and the per-price-level hourly rates of the running
 * shop (price_levels is shop-scoped; codes without a shop price list
 * show a single row with empty level/rate).
 *
 * <p>Filters: {@code code} (labor code prefix).
 */
@Component
public class LaborTypeListReport implements ReportFamily {

    private final ReportService reports;

    public LaborTypeListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "labor-type-list";
    }

    @Override
    public String reportName() {
        return "Labor Type List";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("code", "Code"),
                ReportService.Column.text("title", "Title"),
                ReportService.Column.number("defaultHours", "Default Hours"),
                ReportService.Column.text("levelCode", "Price Level"),
                ReportService.Column.money("hourlyRate", "Hourly Rate")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());

        String code = LaborFilters.str(params.filters(), "code");
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (code != null) {
            where.append(" AND (lc.code LIKE CONCAT(?, '%')"
                    + " OR lc.title LIKE CONCAT('%', ?, '%'))");
            args.add(code);
            args.add(code);
        }

        String baseQuery = "SELECT lc.code AS code, lc.title AS title,"
                + " COALESCE(lc.default_hours, 0) AS defaultHours,"
                + " pl.code AS levelCode, lp.hourly_rate AS hourlyRate"
                + " FROM labor_codes lc"
                + " LEFT JOIN labor_prices lp ON lp.labor_code_id ="
                + " lc.labor_code_id"
                + " LEFT JOIN price_levels pl ON pl.price_level_id ="
                + " lp.price_level_id AND pl.shop_id = ?"
                + where
                + " ORDER BY lc.code, pl.price_level_id";

        String countQuery = "SELECT COUNT(*)"
                + " FROM labor_codes lc"
                + " LEFT JOIN labor_prices lp ON lp.labor_code_id ="
                + " lc.labor_code_id"
                + " LEFT JOIN price_levels pl ON pl.price_level_id ="
                + " lp.price_level_id AND pl.shop_id = ?"
                + where;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptLaborTypeList");
    }
}
