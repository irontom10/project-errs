package net.errs.common.web;

import java.util.*;
import java.math.BigDecimal;
import net.errs.engine.ErrsException;

/** Shared server-owned list contract. No query or sort expression from the browser
 * is interpolated into SQL. Modules provide typed columns and safe expressions. */
public final class ListForm {
    private ListForm() {}
    public record Column(String key, String label, String type) {}
    public record Row(String href, String customerHref, List<String> cells) {}
    public record Request(Map<String,String> params, int page, String sort, boolean descending) {
        public String value(String key) { return params.getOrDefault(key, ""); }
        public String direction() { return descending ? " DESC" : " ASC"; }
        public boolean exporting() { return "csv".equals(value("export")); }
        public int limit() { return exporting() ? MAX_EXPORT : SIZE; }
        public int offset() { return exporting() ? 0 : page * SIZE; }
        public void checkExport(long count) {
            if (exporting() && count > MAX_EXPORT) throw new ErrsException.Validation("Export exceeds 100,000 rows. Narrow your filters.");
        }
        public BigDecimal amount(String key) {
            String v = value(key);
            if (v.isBlank()) return null;
            try { return new BigDecimal(v); }
            catch (NumberFormatException e) { throw new ErrsException.Validation("Invalid amount"); }
        }
    }
    public static final int SIZE = 50;
    public static final int MAX_EXPORT = 100000;
    public static Request request(Map<String,String> params, List<Column> columns, String defaultSort, boolean defaultDesc) {
        String sort = params.getOrDefault("sort", defaultSort);
        if (columns.stream().noneMatch(c -> c.key().equals(sort))) throw new ErrsException.Validation("Invalid list sort");
        int page;
        try { page = Integer.parseInt(params.getOrDefault("page","0")); }
        catch (NumberFormatException e) { throw new ErrsException.Validation("Invalid page"); }
        if (page < 0 || page > 100000) throw new ErrsException.Validation("Invalid page");
        return new Request(Map.copyOf(params), page, sort, "desc".equals(params.getOrDefault("dir", defaultDesc ? "desc" : "asc")));
    }
    public record Result(List<Row> rows, long count) {}
    public static org.springframework.http.ResponseEntity<byte[]> csv(List<Column> columns, Result result, String filename) {
        StringBuilder b = new StringBuilder();
        csvRow(b,columns.stream().map(Column::label).toList());
        for (Row row:result.rows()) csvRow(b,row.cells());
        return org.springframework.http.ResponseEntity.ok()
                .header("Content-Disposition","attachment; filename=\""+filename+"\"")
                .header("Cache-Control","no-store")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private static void csvRow(StringBuilder b, List<String> cells) {
        for(int i=0;i<cells.size();i++){
            if(i>0)b.append(',');
            String v=text(cells.get(i));
            // Treat spreadsheet formulas as text (including leading control characters).
            if(v.stripLeading().matches("(?s)^[=+@-].*") || v.startsWith("\t") || v.startsWith("\r")) v="'"+v;
            b.append('"').append(v.replace("\"","\"\"")).append('"');
        }
        b.append("\r\n");
    }
    public static String text(Object value) { return value == null ? "" : value.toString(); }
    public static void like(StringBuilder sql, List<Object> args, String expr, String value) {
        if (!value.isBlank()) {
            sql.append(" AND ").append(expr).append(" LIKE ? ESCAPE '!'");
            args.add("%" + value.replace("!", "!!").replace("%","!%").replace("_","!_") + "%");
        }
    }
    public static void date(StringBuilder sql, List<Object> args, String expr, String value, boolean maximum) {
        if (!value.isBlank()) {
            try {
                var d = java.time.LocalDate.parse(value);
                sql.append(" AND ").append(expr).append(maximum ? " < ?" : " >= ?");
                args.add(java.sql.Date.valueOf(maximum ? d.plusDays(1) : d));
            } catch (java.time.DateTimeException e) { throw new ErrsException.Validation("Invalid date"); }
        }
    }
}
