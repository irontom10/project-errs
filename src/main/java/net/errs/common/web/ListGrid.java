package net.errs.common.web;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.engine.ErrsException;

/** Shared list query contract. SQL expressions are declared by the module,
 * never accepted from HTTP parameters. Filters apply before pagination. */
public final class ListGrid {
    private ListGrid() {}
    public record Column(String key, String label, String kind, String sql) {}
    public record Sort(String key, String direction) {
        public String value() { return key + ":" + direction; }
        public String next(String column) {
            return column + ":" + (column.equals(key) && "asc".equals(direction) ? "desc" : "asc");
        }
        public String aria(String column) {
            return !column.equals(key) ? "none" : "asc".equals(direction) ? "ascending" : "descending";
        }
    }
    public record Filter(String sql, List<Object> args) {}
    public record Page<T>(List<T> items, long total, int page, int size) {
        public int pages() { return (int)((total + size - 1) / size); }
    }
    public static int size(int requested) { return Math.max(1, Math.min(500, requested)); }
    public static int page(int requested, long total, int size) {
        return (int)Math.max(1L,Math.min((long)requested,Math.max(1L,(total+size-1)/size)));
    }

    public static Sort sort(Map<String,String> form, List<Column> columns, String fallback) {
        // The fallback is either a column key (ascending) or a full
        // "key:dir" — grids with a meaningful opening sort (AR opens
        // balance:desc, biggest receivable first) pass the direction.
        String def = fallback.contains(":") ? fallback : fallback + ":asc";
        String value = form.getOrDefault("order", form.getOrDefault("sort", def));
        String[] pieces = value.split(":", -1);
        if (pieces.length != 2 || !List.of("asc","desc").contains(pieces[1])
                || columns.stream().noneMatch(c -> c.key().equals(pieces[0])))
            throw new ErrsException.Validation("Invalid list sort");
        return new Sort(pieces[0], pieces[1]);
    }

    public static String orderBy(List<Column> columns, Sort sort, String tie) {
        String expression = columns.stream().filter(c -> c.key().equals(sort.key()))
                .findFirst().orElseThrow().sql();
        return expression + ("desc".equals(sort.direction()) ? " DESC" : " ASC") + ", " + tie;
    }

    public static Filter filters(Map<String,String> form, List<Column> columns) {
        StringBuilder sql = new StringBuilder();
        List<Object> args = new ArrayList<>();
        for (Column c : columns) {
            String key = "f_" + c.key();
            if ("text".equals(c.kind())) {
                String value = trimmed(form.get(key));
                if (!value.isEmpty()) {
                    sql.append(" AND ").append(c.sql()).append(" LIKE ? ESCAPE '!'");
                    args.add("%" + value.replace("!","!!").replace("%","!%").replace("_","!_") + "%");
                }
            } else if ("number".equals(c.kind()) || "date".equals(c.kind())) {
                String lo = trimmed(form.get(key + "Min")), hi = trimmed(form.get(key + "Max"));
                if ("number".equals(c.kind())) {
                    BigDecimal min = decimal(lo, c.label()), max = decimal(hi, c.label());
                    if (min != null && max != null && min.compareTo(max) > 0)
                        throw new ErrsException.Validation(c.label() + ": minimum exceeds maximum");
                    if (min != null) { sql.append(" AND ").append(c.sql()).append(" >= ?"); args.add(min); }
                    if (max != null) { sql.append(" AND ").append(c.sql()).append(" <= ?"); args.add(max); }
                } else {
                    LocalDate min = date(lo, c.label()), max = date(hi, c.label());
                    if (min != null && max != null && min.isAfter(max))
                        throw new ErrsException.Validation(c.label() + ": start exceeds end");
                    if (min != null) { sql.append(" AND ").append(c.sql()).append(" >= ?"); args.add(min.toString()); }
                    // Exclusive upper bound computed in Java: a plain
                    // `col < ?` is the only spelling both stores accept
                    // with a bound string parameter — DATE_ADD(?,
                    // INTERVAL 1 DAY) and TIMESTAMPADD(DAY, 1, ?) both
                    // break on the portable H2 store (QA-OFFICE F2).
                    // Same semantics: ending day inclusive.
                    if (max != null) { sql.append(" AND ").append(c.sql()).append(" < ?"); args.add(max.plusDays(1).toString()); }
                }
            }
        }
        return new Filter(sql.toString(), List.copyOf(args));
    }
    private static String trimmed(String v) { return v == null ? "" : v.trim(); }
    private static BigDecimal decimal(String value, String label) {
        if (value.isEmpty()) return null;
        try {
            if (value.length() > 40) throw new NumberFormatException();
            BigDecimal n = new BigDecimal(value);
            if (n.scale() < 0 || n.scale() > 8 || n.precision() - n.scale() > 18)
                throw new NumberFormatException();
            return n;
        } catch (NumberFormatException ex) { throw new ErrsException.Validation(label + ": invalid number"); }
    }
    private static LocalDate date(String value, String label) {
        if (value.isEmpty()) return null;
        try { return LocalDate.parse(value); }
        catch (java.time.format.DateTimeParseException ex) { throw new ErrsException.Validation(label + ": invalid date"); }
    }
}
