package net.errs.internal.reports.system;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Interface Exports report: legacy rptSentToPeach (Peachtree export
 * listing) and rptSentToQB (QuickBooks export listing) — report matrix
 * route summary: interface-exports consolidates the two legacy names,
 * System category.
 *
 * <p>Lists the records linked for export to each external accounting
 * system ({@code external_record_links} joined to
 * {@code external_systems}, the matrix tables for both legacy rows):
 * system code/name, linked entity type, local id, legacy table and
 * legacy id. {@code system} filter: substring match on the external
 * system code (case-insensitive); conventional values are {@code peach}
 * and {@code qb}; no filter lists every linked system.
 *
 * <p>Isolation semantics: {@code external_systems} and
 * {@code external_record_links} are GLOBAL import-mapping tables —
 * neither has a shop_id column (verified with DESCRIBE against
 * errs_db_2, like the global parts catalog in the inventory families).
 * The report is therefore intentionally shop-agnostic; filters narrow
 * it by system and entity type.
 */
@Component
public class InterfaceExportsReport implements ReportFamily {

    private final ReportService reports;

    public InterfaceExportsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "interface-exports";
    }

    @Override
    public String reportName() {
        return "Interface Exports";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("systemCode", "System"),
                ReportService.Column.text("systemName", "System Name"),
                ReportService.Column.text("entityType", "Entity Type"),
                ReportService.Column.number("localId", "Local ID"),
                ReportService.Column.text("externalTable", "Legacy Table"),
                ReportService.Column.text("externalId", "Legacy ID"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");

        String system = SysSql.str(params.filters().get("system"));
        if (system != null && !system.isEmpty()) {
            where.append(" AND es.system_code LIKE ?");
            args.add("%" + system + "%");
        }
        String entityType = SysSql.str(params.filters().get("entityType"));
        if (entityType != null && !entityType.isEmpty()) {
            where.append(" AND esl.entity_type = ?");
            args.add(entityType);
        }

        String baseQuery = """
                SELECT es.system_code AS systemCode,
                       es.display_name AS systemName,
                       esl.entity_type AS entityType,
                       esl.local_id AS localId,
                       esl.external_table AS externalTable,
                       esl.external_id AS externalId
                FROM external_record_links esl
                JOIN external_systems es
                  ON es.external_system_id = esl.external_system_id"""
                + where + """
                
                ORDER BY es.system_code, esl.entity_type, esl.local_id
                """;

        return reports.executeReport(baseQuery, SysSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptSentToPeach", "rptSentToQB");
    }
}