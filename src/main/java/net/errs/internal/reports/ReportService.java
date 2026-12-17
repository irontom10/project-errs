package net.errs.internal.reports;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineHolder;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Base reporting service: shared infrastructure for all 107 report families.
 * Provides parameter handling, monetary precision, pagination, shop isolation,
 * and output format support (HTML preview, print, PDF, CSV).
 */
@Service
public class ReportService {

    protected final EngineHolder engines;

    public ReportService(EngineHolder engines) {
        this.engines = engines;
    }

    public EngineHolder engines() {
        return engines;
    }

    /**
     * Legacy frmCopysToPrint copies count: 1..5; invalid/blank -> 1
     * (the legacy dialog defaulted to a single copy). Shared by the
     * print page controller and the PDF endpoint so both output paths
     * apply identical bounds.
     */
    public static int clampCopies(String raw) {
        try {
            return Math.min(5, Math.max(1, Integer.parseInt(
                    raw == null ? "1" : raw.trim())));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    /** Interactive browsing stays bounded; full document export has its
     * own explicit, larger bound. Never silently return a partial document. */
    public static final int MAX_PAGE_ROWS = 1000;
    public static final int MAX_EXPORT_ROWS = 10000;

    public static int interactiveSize(int size) {
        return size < 1 || size > MAX_PAGE_ROWS ? 100 : size;
    }

    /** Legacy footer date: "EEEE, MMMM d, uuuu" US format. Shared by
     *  the print page, the document PDF and the list PDF so browser
     *  print and PDF footers always agree (kb/16). */
    public static String printedOn() {
        return java.time.LocalDate.now().format(
                java.time.format.DateTimeFormatter.ofPattern(
                        "EEEE, MMMM d, uuuu", java.util.Locale.US));
    }

    public static Map<String, Object> reportFilters(Map<String, String> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (raw != null) result.putAll(raw);
        for (String key : List.of("from", "to", "page", "size", "copies")) {
            result.remove(key);
        }
        return result;
    }

    /** Execute a complete, bounded export in one family invocation.
     * This preserves that family's own totals semantics and ordering. */
    public static ReportResult export(ReportFamily family, ReportParams params) {
        ReportParams full = new ReportParams(params.from(), params.to(),
                params.filters(), 0, MAX_EXPORT_ROWS,
                params.sortBy(), params.sortDir());
        ReportResult result = family.execute(full);
        if (result.totalCount() != result.rows().size()
                || result.rows().size() > MAX_EXPORT_ROWS) {
            throw new ErrsException.Validation(
                    "Report cannot be exported completely ("
                    + result.rows().size() + " of " + result.totalCount()
                    + " records). Narrow the criteria; export limit is "
                    + MAX_EXPORT_ROWS + " rows.");
        }
        return result;
    }

    /** Report parameter bundle: date range, filters, pagination. */
    public record ReportParams(
            LocalDate from,
            LocalDate to,
            Map<String, Object> filters,
            int page,
            int size,
            String sortBy,
            String sortDir) {
        
        public ReportParams {
            if (page < 0) page = 0;
            if (size < 1 || size > MAX_EXPORT_ROWS) size = 100;
            if (filters == null) filters = Map.of();
            if (sortBy == null) sortBy = "";
            if (sortDir == null || (!sortDir.equalsIgnoreCase("asc") 
                    && !sortDir.equalsIgnoreCase("desc"))) {
                sortDir = "asc";
            }
            // QA-4: inverted from>to is the F1 contract (QA-OFFICE
            // matrix P9; Boundary.dateRange enforces it for page
            // from/to pairs) — an impossible period is a 400 at the
            // canonical edge, never a silently empty report. One-
            // sided and equal ranges stay valid.
            if (from != null && to != null && from.isAfter(to)) {
                throw new ErrsException.Validation(
                        "from: start exceeds end");
            }
        }
    }

    /** Report result: rows, totals, metadata. */
    public record ReportResult(
            List<Map<String, Object>> rows,
            Map<String, Object> totals,
            long totalCount,
            int page,
            int size,
            Map<String, Object> metadata) {
        
        public ReportResult {
            if (rows == null) rows = List.of();
            if (totals == null) totals = Map.of();
            if (metadata == null) metadata = Map.of();
        }
    }

    /** Column definition for report layout. */
    public record Column(
            String key,
            String label,
            String type, // text, number, money, date
            int width,
            boolean sortable,
            boolean showInTotal) {
        
        public static Column text(String key, String label) {
            return new Column(key, label, "text", 150, true, false);
        }
        
        public static Column money(String key, String label) {
            return new Column(key, label, "money", 100, true, true);
        }
        
        public static Column number(String key, String label) {
            return new Column(key, label, "number", 80, true, true);
        }
        
        public static Column date(String key, String label) {
            return new Column(key, label, "date", 100, true, false);
        }
    }

    /** Execute a report query with shop isolation and pagination. */
    public ReportResult executeReport(
            String baseQuery,
            String countQuery,
            List<Object> params,
            ReportParams rp,
            List<Column> columns) {
        
        long shopId = engines.engine().config().shopId();
        
        return engines.engine().readTx(conn -> {
            // Count total rows
            Long total = EngineDb.querySingle(conn, countQuery,
                    rs -> rs.getLong(1), params.toArray());
            
            // Fetch page
            String pagedQuery = baseQuery + " LIMIT ? OFFSET ?";
            List<Object> pageParams = new java.util.ArrayList<>(params);
            pageParams.add(rp.size());
            pageParams.add((long) rp.page() * rp.size());
            
            List<Map<String, Object>> rows = EngineDb.queryList(conn,
                    pagedQuery,
                    rs -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (Column col : columns) {
                            Object val = getCellValue(rs, col.key(), col.type());
                            row.put(col.key(), val);
                        }
                        return row;
                    },
                    pageParams.toArray());
            
            // Compute totals for money/number columns
            Map<String, Object> totals = new LinkedHashMap<>();
            for (Column col : columns) {
                if (col.showInTotal()) {
                    totals.put(col.key(), computeColumnTotal(rows, col.key()));
                }
            }
            
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("shopId", shopId);
            metadata.put("generatedAt", java.time.LocalDateTime.now());
            metadata.put("columns", columns);
            
            return new ReportResult(rows, totals, total, rp.page(), rp.size(),
                    metadata);
        });
    }

    /** Get cell value with type coercion. */
    private Object getCellValue(java.sql.ResultSet rs, String key, 
                                String type) throws java.sql.SQLException {
        Object val = rs.getObject(key);
        if (val == null) return null;
        
        return switch (type) {
            case "money" -> val instanceof BigDecimal 
                    ? ((BigDecimal) val).setScale(2, java.math.RoundingMode.HALF_UP)
                    : new BigDecimal(val.toString()).setScale(2, 
                            java.math.RoundingMode.HALF_UP);
            case "number" -> val instanceof Number ? val : val;
            case "date" -> val instanceof java.sql.Date 
                    ? val.toString() : val;
            default -> val;
        };
    }

    /** Compute column total from rows. */
    private BigDecimal computeColumnTotal(List<Map<String, Object>> rows,
                                          String columnKey) {
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> row : rows) {
            Object val = row.get(columnKey);
            if (val instanceof BigDecimal bd) {
                total = total.add(bd);
            } else if (val instanceof Number num) {
                total = total.add(new BigDecimal(num.toString()));
            }
        }
        return total.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /** Build date range filter clause. */
    public String dateRangeClause(String dateColumn, ReportParams rp) {
        if (rp.from() == null && rp.to() == null) return "";
        
        StringBuilder clause = new StringBuilder();
        if (rp.from() != null) {
            clause.append(dateColumn).append(" >= ? AND ");
        }
        if (rp.to() != null) {
            clause.append(dateColumn).append(" <= ?");
        } else if (rp.from() != null) {
            clause.append("1=1");
        }
        return clause.toString();
    }

    /** Build filter clause for arbitrary filters. */
    public String filterClause(Map<String, Object> filters) {
        if (filters == null || filters.isEmpty()) return "";
        
        StringBuilder clause = new StringBuilder();
        for (Map.Entry<String, Object> entry : filters.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (val == null) continue;
            
            if (clause.length() > 0) clause.append(" AND ");
            
            // Simple equality filter; reports can override for complex logic
            clause.append(key).append(" = ?");
        }
        return clause.toString();
    }

    /** Extract filter values in order. */
    public List<Object> extractFilterValues(Map<String, Object> filters) {
        if (filters == null || filters.isEmpty()) return List.of();
        
        List<Object> values = new java.util.ArrayList<>();
        for (Object val : filters.values()) {
            if (val != null) values.add(val);
        }
        return values;
    }
}