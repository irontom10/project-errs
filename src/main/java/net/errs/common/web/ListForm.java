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
        public int offset() { return page * SIZE; }
        public BigDecimal amount(String key) {
            String v = value(key);
            if (v.isBlank()) return null;
            try { return new BigDecimal(v); }
            catch (NumberFormatException e) { throw new ErrsException.Validation("Invalid amount"); }
        }
    }
    public static final int SIZE = 50;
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
