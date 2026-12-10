package net.errs.internal.reports;

import java.util.List;

/**
 * Report family interface: each legacy report (or consolidated family) implements this.
 * Provides report metadata and execution logic.
 */
public interface ReportFamily {

    /** Unique report identifier (e.g., "rptARCustomerList"). */
    String reportId();

    /** Human-readable report name. */
    String reportName();

    /** Report category (WO, AR, AP, GL, etc.). */
    String category();

    /** Column definitions for this report. */
    List<ReportService.Column> columns();

    /** Execute the report with given parameters. */
    ReportService.ReportResult execute(ReportService.ReportParams params);

    /** Legacy report names consolidated into this family (for audit). */
    default List<String> legacyReportNames() {
        return List.of(reportId());
    }
}