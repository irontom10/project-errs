package net.errs.internal.reports.customers;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.EngineHolder;
import net.errs.internal.reports.marketing.MktSql;
import org.springframework.stereotype.Service;

/**
 * Legacy frmCustomerReports selector (kb/16): the Reports/Marketing ->
 * Customer Reports dialog. Seven criteria radios stage a customer set
 * (legacy wrote it into the tblTempCustomerReports temp table) and five
 * output radios format that set: Mailing Labels, Postcards (Avery
 * 5389/4167), Data File (txt / Comma Delimited / doc / MS Word Merge /
 * html / Web Page), Print Report and Preview Report.
 *
 * <p>Criteria -> family mapping (kb/16 matrix): Complete Customer List
 * -> customer-list; Customer History -> cust-history; Customer Not
 * Seen Between -> cust-targeting mode=notwithin; Customer Seen Between
 * -> cust-targeting mode=within; New Customers Between -> new-cust;
 * Customer Source of -> cust-source (source filter); Customer Type Of
 * -> cust-type (type filter). Preview/Print outputs redirect to the
 * family's own view/print routes; the Labels/Postcards/Data File
 * outputs render the staged population itself, exactly like the legacy
 * temp-table feed (rptMailingLabels / rptCustomerPostCards* read
 * tblTempCustomerReports; the postcard Detail formula composes
 * CompanyName / CustName / Address / City, State Zip).
 *
 * <p>Population semantics mirror the mapped families: seen/notseen use
 * the shop-scoped last-service window (cust-targeting), new-cust uses
 * the customer-since window, source/type are exact equality on the
 * migrated legacy columns (migration 006). The population SQL is
 * portable: date bounds are computed in Java and bound as plain
 * parameters (QA-OFFICE F2 lesson).
 */
@Service
public class CustomerReportSelectorService {

    /** Criteria radio values (legacy frmWhereTo option labels). */
    public static final Set<String> CRITERIA = Set.of(
            "complete", "history", "notseen", "seen",
            "new", "source", "type");

    /** Output radio values (legacy frmWhereTo option labels). */
    public static final Set<String> OUTPUTS = Set.of(
            "labels", "postcards", "datafile", "print", "preview");

    /** Legacy cboPostType value list. */
    public static final Set<String> POST_TYPES = Set.of("5389", "4167");

    /** Legacy cboFileType value list (value -> label). */
    public static final Map<String, String> FILE_TYPES = new LinkedHashMap<>();

    /** Staging bound for the population feed — deliberately NOT
     *  ReportService.MAX_EXPORT_ROWS (the per-shop document-export
     *  cap): customers has no shop_id — a global pool across all
     *  shops (the shop-scoping decision is pending, QA-OFFICE QA-2)
     *  — so a legitimately staged population scales with the whole
     *  pool (import history + fixture growth), not with one shop's
     *  documents. The bound keeps the feed fail-closed like every
     *  export (the count check and the LIMIT share it; an oversized
     *  set is a Validation, never a silent truncation) with 10x the
     *  document cap as headroom for the pool's ambient growth. When
     *  customers gain a shop_id, populations shrink per shop and the
     *  headroom simply stops being exercised. */
    private static final int POPULATION_MAX_ROWS = 100000;

    static {
        FILE_TYPES.put("txt", "txt");
        FILE_TYPES.put("csv", "Comma Delimited");
        FILE_TYPES.put("doc", "doc");
        FILE_TYPES.put("word", "MS Word Merge");
        FILE_TYPES.put("html", "html");
        FILE_TYPES.put("web", "Web Page");
    }

    private final EngineHolder engines;

    public CustomerReportSelectorService(EngineHolder engines) {
        this.engines = engines;
    }

    /** Validated dialog criteria. History requires a customer; the
     *  source/type criteria require their dropdown pick (the legacy
     *  combo always carried a value). */
    public record Criteria(String kind, LocalDate from, LocalDate to,
                           String customer, String source, String type) {

        public Criteria {
            if (!CRITERIA.contains(kind)) {
                throw new ErrsException.Validation(
                        "invalid criteria: " + kind);
            }
            if (from != null && to != null && from.isAfter(to)) {
                throw new ErrsException.Validation(
                        "from: start exceeds end");
            }
            if (kind.equals("history") && blank(customer)) {
                throw new ErrsException.Validation(
                        "customer required for Customer History");
            }
            if (kind.equals("source") && blank(source)) {
                throw new ErrsException.Validation(
                        "source required for Customer Source of");
            }
            if (kind.equals("type") && blank(type)) {
                throw new ErrsException.Validation(
                        "type required for Customer Type Of");
            }
        }

        static boolean blank(String s) {
            return s == null || s.trim().isEmpty();
        }
    }

    /** Validated dialog output (postcards type + data-file options). */
    public record Output(String kind, String postType,
                         String fileType, String fileName) {

        public Output {
            if (!OUTPUTS.contains(kind)) {
                throw new ErrsException.Validation(
                        "invalid output: " + kind);
            }
            if (kind.equals("postcards") && !POST_TYPES.contains(
                    postType == null ? "" : postType)) {
                throw new ErrsException.Validation(
                        "invalid postcard type: " + postType);
            }
            if (kind.equals("datafile") && !FILE_TYPES.containsKey(
                    fileType == null ? "" : fileType)) {
                throw new ErrsException.Validation(
                        "invalid file type: " + fileType);
            }
        }
    }

    /** Dispatch target: Preview/Print carry a mapped family
     *  (reportId + route "view"/"print"); the Labels/Postcards/Data
     *  File outputs carry their population route and no reportId. */
    public record Target(String kind, String reportId, String reportRoute,
                         LocalDate from, LocalDate to,
                         Map<String, String> filters) {}

    /**
     * Map criteria + output to the target route parameters. Preview/
     * Print carry the criteria into the mapped family (dates only for
     * the Between criteria, exactly like the legacy dialog); the
     * population outputs re-derive the set from the criteria itself.
     */
    public Target dispatch(Criteria criteria, Output output) {
        Map<String, String> filters = new LinkedHashMap<>();
        String reportId;
        boolean dated;
        switch (criteria.kind()) {
            case "complete" -> {
                reportId = "customer-list";
                dated = false;
            }
            case "history" -> {
                reportId = "cust-history";
                filters.put("customerId", criteria.customer().trim());
                dated = false;
            }
            case "notseen" -> {
                reportId = "cust-targeting";
                filters.put("mode", "notwithin");
                dated = true;
            }
            case "seen" -> {
                reportId = "cust-targeting";
                filters.put("mode", "within");
                dated = true;
            }
            case "new" -> {
                reportId = "new-cust";
                dated = true;
            }
            case "source" -> {
                reportId = "cust-source";
                filters.put("source", criteria.source().trim());
                dated = false;
            }
            default -> { // "type"
                reportId = "cust-type";
                filters.put("type", criteria.type().trim());
                dated = false;
            }
        }
        LocalDate from = dated ? criteria.from() : null;
        LocalDate to = dated ? criteria.to() : null;
        String route = switch (output.kind()) {
            case "print" -> "print";
            case "preview" -> "view";
            default -> output.kind(); // labels / postcards / datafile
        };
        boolean familyRoute = route.equals("print") || route.equals("view");
        return new Target(route, familyRoute ? reportId : null,
                route, from, to, filters);
    }

    /** Legacy dropdown feeds: the distinct customer source/type values
     *  in use (the legacy combos listed the tblSourceofCustomer /
     *  tblCustomerTypes masters; migration 006 folded both into the
     *  customers columns, so the values in use are the faithful ERRS
     *  equivalent). */
    public List<String> sourceValues() {
        return distinctValues("customer_source");
    }

    public List<String> typeValues() {
        return distinctValues("customer_type");
    }

    private List<String> distinctValues(String column) {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT DISTINCT " + column + " AS v FROM customers"
                + " WHERE deleted_at IS NULL AND " + column
                + " IS NOT NULL AND " + column + " <> ''"
                + " ORDER BY v",
                rs -> rs.getString(1)));
    }

    /**
     * The staged customer population (legacy tblTempCustomerReports
     * feed): one row per customer with the label/postcard/data-file
     * fields. Bounded by POPULATION_MAX_ROWS (the global pool's
     * staging cap); an oversized set is a Validation, never a silent
     * truncation.
     */
    public List<Map<String, Object>> population(Criteria criteria) {
        List<Object> args = new ArrayList<>();
        args.add(engines.engine().config().shopId());
        StringBuilder where = new StringBuilder();
        switch (criteria.kind()) {
            case "history" -> {
                String cv = criteria.customer().trim();
                Long id = MktSql.tryLong(cv);
                if (id != null) {
                    args.add(id);
                    where.append(" AND t.customerId = ?");
                } else {
                    String like = "%" + cv + "%";
                    args.add(like);
                    args.add(like);
                    where.append(" AND (t.companyName LIKE ?"
                            + " OR t.custName LIKE ?)");
                }
            }
            case "seen" -> appendSeen(where, args, criteria.from(),
                    criteria.to(), true);
            case "notseen" -> appendSeen(where, args, criteria.from(),
                    criteria.to(), false);
            case "new" -> {
                if (criteria.from() != null) {
                    args.add(criteria.from());
                    where.append(" AND t.customerSince >= ?");
                }
                if (criteria.to() != null) {
                    args.add(criteria.to().plusDays(1));
                    where.append(" AND t.customerSince < ?");
                }
            }
            case "source" -> {
                args.add(criteria.source().trim());
                where.append(" AND t.customerSource = ?");
            }
            case "complete" -> { // whole pool: no outer predicate
            }
            default -> { // "type"
                args.add(criteria.type().trim());
                where.append(" AND t.customerType = ?");
            }
        }

        // The shop-scoped last-service subquery precedes every outer
        // predicate in SQL text order, so its parameter stays first.
        // The criteria fragment always leads with AND, so the outer
        // WHERE opens with the tautology. The count wraps the SAME
        // filtered query so it consumes identical parameters.
        String base = populationBase();
        String filtered = "SELECT * FROM (" + base + ") t WHERE 1 = 1"
                + where;
        String countSql = "SELECT COUNT(*) FROM (" + filtered
                + ") pop_count";
        String baseSql = filtered
                + " ORDER BY t.companyName, t.custName, t.customerId";

        return engines.engine().readTx(conn -> {
            Long total = EngineDb.querySingle(conn, countSql,
                    rs -> rs.getLong(1), args.toArray());
            if (total != null && total > POPULATION_MAX_ROWS) {
                throw new ErrsException.Validation(
                        "Customer population exceeds "
                        + POPULATION_MAX_ROWS
                        + " rows; narrow the criteria.");
            }
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(POPULATION_MAX_ROWS);
            return EngineDb.queryList(conn,
                    baseSql + " LIMIT ?",
                    rs -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("customerId", rs.getObject(1));
                        row.put("companyName", rs.getString(2));
                        row.put("custName", rs.getString(3));
                        row.put("address", rs.getString(4));
                        row.put("city", rs.getString(5));
                        row.put("region", rs.getString(6));
                        row.put("postalCode", rs.getString(7));
                        row.put("phone", rs.getString(8));
                        row.put("customerSince", rs.getObject(9));
                        row.put("customerSource", rs.getString(10));
                        row.put("customerType", rs.getString(11));
                        return row;
                    },
                    pageArgs.toArray());
        });
    }

    /**
     * Shared population SQL (H2GridSqlCompatTest pins it): one row per
     * non-deleted customer with the legacy temp-table fields, the
     * billing-preferred address join (MktSql) and the shop-scoped
     * last-service subquery (1 parameter: the shop id, first in text
     * order). Portable shape: DATE() only over a datetime column,
     * scalar subqueries, derived table — no MySQL-only functions.
     */
    public static String populationBase() {
        return """
                 SELECT c.customer_id AS customerId,
                        COALESCE(c.company_name, '') AS companyName,
                        TRIM(CONCAT(COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS custName,
                        COALESCE(ca.address_line1, '') AS address,
                        COALESCE(ca.city, '') AS city,
                        COALESCE(ca.region, '') AS region,
                        COALESCE(ca.postal_code, '') AS postalCode,
                        COALESCE((SELECT cc.phone FROM customer_contacts
                           cc WHERE cc.customer_id = c.customer_id
                           ORDER BY cc.is_primary DESC, cc.contact_id
                           LIMIT 1), '') AS phone,
                        COALESCE(c.customer_since,
                           DATE(c.created_at)) AS customerSince,
                        COALESCE(c.customer_source, '') AS customerSource,
                        COALESCE(c.customer_type, '') AS customerType,
                        (SELECT MAX(w.created_at) FROM work_orders w
                          WHERE w.customer_id = c.customer_id
                            AND w.shop_id = ?) AS lastService
                   FROM customers c
                """ + MktSql.primaryContactAddressJoins() + """

                 WHERE c.deleted_at IS NULL
                """;
    }

    /**
     * Seen/notseen window over the shop-scoped last service, mirroring
     * the cust-targeting family exactly (never-served customers fall
     * into notseen; a one-sided range keeps the legacy OR shape).
     * Appends the outer WHERE fragment and its java.sql.Date binds.
     */
    public static void appendSeen(StringBuilder where,
                                  List<Object> args,
                                  LocalDate from, LocalDate to,
                                  boolean seen) {
        if (seen) {
            if (from != null) {
                args.add(java.sql.Date.valueOf(from));
                where.append(" AND t.lastService >= ?");
            }
            if (to != null) {
                args.add(java.sql.Date.valueOf(to.plusDays(1)));
                where.append(" AND t.lastService < ?");
            }
            if (from == null && to == null) {
                where.append(" AND t.lastService IS NOT NULL");
            }
        } else {
            where.append(" AND (t.lastService IS NULL");
            if (from != null) {
                args.add(java.sql.Date.valueOf(from));
                where.append(" OR t.lastService < ?");
            }
            if (to != null) {
                args.add(java.sql.Date.valueOf(to.plusDays(1)));
                where.append(" OR t.lastService >= ?");
            }
            where.append(")");
        }
    }

    /** Shop identity for the postcard return-address block (legacy
     *  tblMCI SetupID 1 feed: company name, address, city/state/zip,
     *  phone). NULL-safe: unset fields coalesce to '' so the template
     *  never prints a literal "null". */
    public Map<String, String> shopIdentity() {
        return engines.engine().readTx(conn -> EngineDb.querySingle(conn,
                "SELECT COALESCE(name, ''), COALESCE(address_line1, ''),"
                + " COALESCE(address_line2, ''), COALESCE(city, ''),"
                + " COALESCE(region, ''), COALESCE(postal_code, ''),"
                + " COALESCE(phone, '') FROM shops"
                + " WHERE shop_id = ?",
                rs -> {
                    Map<String, String> shop = new LinkedHashMap<>();
                    shop.put("name", rs.getString(1));
                    shop.put("address1", rs.getString(2));
                    shop.put("address2", rs.getString(3));
                    shop.put("city", rs.getString(4));
                    shop.put("region", rs.getString(5));
                    shop.put("postal", rs.getString(6));
                    shop.put("phone", rs.getString(7));
                    return shop;
                },
                engines.engine().config().shopId()));
    }

    /** Rendered data-file download: name + content type + body. */
    public record DataFile(String fileName, String contentType,
                           String body) {}

    /**
     * Data File output: the staged population serialized in the
     * legacy cboFileType format under the legacy File Name (sanitized;
     * blank falls back to CustomerReports). doc / MS Word Merge ship
     * Word-compatible HTML under a .doc name — the ERRS equivalent of
     * the legacy Word export (no binary DOC writer in the tree).
     */
    public DataFile dataFile(Criteria criteria, Output output) {
        List<Map<String, Object>> rows = population(criteria);
        String[] headers = {"CompanyName", "CustName", "Address",
                "City", "State", "PostalCode", "Phone"};
        String[] keys = {"companyName", "custName", "address",
                "city", "region", "postalCode", "phone"};
        String type = output.fileType();
        String body;
        String contentType;
        String extension;
        switch (type) {
            case "txt" -> {
                StringBuilder sb = new StringBuilder();
                sb.append(String.join("\t", headers)).append("\r\n");
                for (Map<String, Object> row : rows) {
                    sb.append(String.join("\t", text(row, keys)))
                            .append("\r\n");
                }
                body = sb.toString();
                contentType = "text/plain; charset=UTF-8";
                extension = ".txt";
            }
            case "csv" -> {
                StringBuilder sb = new StringBuilder();
                sb.append(csvJoin(List.of(headers))).append("\r\n");
                for (Map<String, Object> row : rows) {
                    sb.append(csvJoin(text(row, keys))).append("\r\n");
                }
                body = sb.toString();
                contentType = "text/csv; charset=UTF-8";
                extension = ".csv";
            }
            case "doc", "word" -> {
                body = htmlTable(rows, headers, keys,
                        type.equals("word"));
                contentType = "application/msword";
                extension = ".doc";
            }
            default -> { // html / web
                body = htmlTable(rows, headers, keys, false);
                contentType = "text/html; charset=UTF-8";
                extension = ".html";
            }
        }
        return new DataFile(fileName(output.fileName(), extension),
                contentType, body);
    }

    private static List<String> text(Map<String, Object> row,
                                     String[] keys) {
        List<String> out = new ArrayList<>(keys.length);
        for (String key : keys) {
            Object v = row.get(key);
            out.add(v == null ? "" : v.toString());
        }
        return out;
    }

    /** RFC 4180 join (same contract as the report CSV endpoint). */
    private static String csvJoin(List<String> fields) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                sb.append(",");
            }
            String f = fields.get(i);
            if (f.contains(",") || f.contains("\"") || f.contains("\n")) {
                sb.append("\"").append(f.replace("\"", "\"\""))
                        .append("\"");
            } else {
                sb.append(f);
            }
        }
        return sb.toString();
    }

    private static String htmlTable(List<Map<String, Object>> rows,
                                    String[] headers, String[] keys,
                                    boolean wordMerge) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"UTF-8\"/>\n");
        if (wordMerge) {
            sb.append("<title>Customer Reports</title>\n");
        }
        sb.append("</head>\n<body>\n<table border=\"1\">\n<tr>");
        for (String h : headers) {
            sb.append("<th>").append(h).append("</th>");
        }
        sb.append("</tr>\n");
        for (Map<String, Object> row : rows) {
            sb.append("<tr>");
            for (String key : keys) {
                Object v = row.get(key);
                sb.append("<td>")
                        .append(v == null ? "" : escape(v.toString()))
                        .append("</td>");
            }
            sb.append("</tr>\n");
        }
        sb.append("</table>\n</body>\n</html>\n");
        return sb.toString();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    /** Legacy File Name sanitized: basename characters only, blank
     *  falls back to the CustomerReports default. A typed extension is
     *  stripped before the file type's own extension is appended, so
     *  the served name always matches the serialization. */
    static String fileName(String raw, String extension) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            return "CustomerReports" + extension;
        }
        int slash = Math.max(name.lastIndexOf('/'),
                name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (char ch : name.toCharArray()) {
            if (Character.isLetterOrDigit(ch) || ch == '.'
                    || ch == '_' || ch == '-') {
                sb.append(ch);
            } else if (ch == ' ' && sb.length() > 0) {
                sb.append('_');
            }
        }
        String out = sb.toString();
        if (out.isEmpty()) {
            return "CustomerReports" + extension;
        }
        // Strip a typed extension so the served name always carries
        // the file type's own extension (txt/csv/doc/html).
        for (String known : List.of(".txt", ".csv", ".doc", ".htm",
                ".html")) {
            if (out.toLowerCase().endsWith(known)) {
                out = out.substring(0, out.length() - known.length());
                break;
            }
        }
        return out.isEmpty() ? "CustomerReports" + extension
                : out + extension;
    }
}