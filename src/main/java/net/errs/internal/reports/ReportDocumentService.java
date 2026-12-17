package net.errs.internal.reports;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.internal.system.ShopPreferences;
import org.springframework.stereotype.Service;

/**
 * Single-record legacy print documents (kb/16): the invoice, estimate
 * and mechanic-worksheet paper documents as one record each — header
 * band with shop identity, customer/vehicle info boxes, parts+labor
 * grids, a totals column and the signature line. The families
 * (wo-invoice, wo-estimate, mech-worksheet) keep their list contract
 * for view/JSON/CSV; this service feeds the print route's document
 * mode only.
 *
 * <p>Everything the template renders is pre-formatted here (money as
 * strings, rows as string maps) so the print template stays a thin,
 * reusable legacy-document primitive: sections carry their own column
 * metadata and no reportId branching.</p>
 */
@Service
public class ReportDocumentService {

    private static final DecimalFormat MONEY = new DecimalFormat(
            "$#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));

    private final ReportService reports;

    public ReportDocumentService(ReportService reports) {
        this.reports = reports;
    }

    /** Legacy Invoice #3 document (rep_inv_print). */
    public Map<String, Object> invoice(String number) {
        return reports.engines().engine().readTx(conn -> {
            Map<String, Object> head = EngineDb.querySingle(conn,
                    "SELECT i.invoice_number, i.issued_on, i.status,"
                    + " i.subtotal, i.tax_amount, i.total_amount,"
                    + " i.bill_to_name,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))) AS customer,"
                    + " TRIM(CONCAT_WS(', ', ca.address_line1,"
                    + " ca.address_line2, ca.city, ca.region,"
                    + " ca.postal_code)) AS customer_address,"
                    + vehicleExpr("a") + " AS vehicle"
                    + " FROM invoices i"
                    + " JOIN customers c ON c.customer_id = i.customer_id"
                    + " LEFT JOIN work_orders w"
                    + " ON w.work_order_id = i.work_order_id"
                    + " LEFT JOIN assets a ON a.asset_id = w.asset_id"
                    + " LEFT JOIN customer_addresses ca"
                    + " ON ca.address_id = (SELECT p.address_id FROM"
                    + " customer_addresses p WHERE p.customer_id ="
                    + " i.customer_id ORDER BY"
                    + " (p.address_kind = 'billing') DESC,"
                    + " p.address_id ASC LIMIT 1)"
                    + " WHERE i.shop_id = ? AND i.invoice_number = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("docNumber", rs.getString(1));
                        m.put("docDate", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("subtotal", rs.getBigDecimal(4));
                        m.put("tax", rs.getBigDecimal(5));
                        m.put("total", rs.getBigDecimal(6));
                        m.put("billTo", rs.getString(7));
                        m.put("customer", rs.getString(8));
                        m.put("customerAddress", rs.getString(9));
                        m.put("vehicle", rs.getString(10));
                        return m;
                    }, shopId(), number);
            if (head == null) {
                throw new ErrsException.NotFound(
                        "invoice not found: " + number);
            }
            long invoiceId = invoiceIdOf(conn, number);
            List<Map<String, Object>> lines = EngineDb.queryList(conn,
                    "SELECT line_kind, description, quantity, unit_price,"
                    + " line_subtotal FROM invoice_lines"
                    + " WHERE invoice_id = ? ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = row(rs.getString(2),
                                rs.getBigDecimal(3),
                                rs.getBigDecimal(4),
                                rs.getBigDecimal(5));
                        m.put("kind", rs.getString(1));
                        return m;
                    },
                    invoiceId);
            Map<String, Object> doc = base(conn, "INVOICE", "Invoice #",
                    "Issued:");
            doc.put("docNumber", head.get("docNumber"));
            doc.put("docDate", head.get("docDate"));
            doc.put("status", head.get("status"));
            doc.put("customer", blank(head.get("billTo"))
                    ? head.get("customer") : head.get("billTo"));
            doc.put("customerAddress", head.get("customerAddress"));
            doc.put("vehicle", head.get("vehicle"));
            doc.put("sections", lineSections(lines));
            List<Map<String, Object>> totals = new ArrayList<>();
            totals.add(total("Subtotal", money(head.get("subtotal"))));
            totals.add(total("Sales tax", money(head.get("tax"))));
            totals.add(total("Invoice total", money(head.get("total"))));
            doc.put("totals", totals);
            return doc;
        });
    }

    /** Legacy Estimate Detail print document (rep_est_print). */
    public Map<String, Object> estimate(String number) {
        return reports.engines().engine().readTx(conn -> {
            Map<String, Object> head = EngineDb.querySingle(conn,
                    "SELECT e.estimate_number, e.created_at, e.status,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))) AS customer,"
                    + " TRIM(CONCAT_WS(', ', ca.address_line1,"
                    + " ca.address_line2, ca.city, ca.region,"
                    + " ca.postal_code)) AS customer_address,"
                    + vehicleExpr("a") + " AS vehicle"
                    + " FROM estimates e"
                    + " JOIN customers c ON c.customer_id = e.customer_id"
                    + " LEFT JOIN assets a"
                    + " ON a.asset_id = e.asset_id"
                    + " LEFT JOIN customer_addresses ca"
                    + " ON ca.address_id = (SELECT p.address_id FROM"
                    + " customer_addresses p WHERE p.customer_id ="
                    + " e.customer_id ORDER BY"
                    + " (p.address_kind = 'billing') DESC,"
                    + " p.address_id ASC LIMIT 1)"
                    + " WHERE e.shop_id = ? AND e.estimate_number = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("docNumber", rs.getString(1));
                        m.put("docDate", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("customer", rs.getString(4));
                        m.put("customerAddress", rs.getString(5));
                        m.put("vehicle", rs.getString(6));
                        return m;
                    }, shopId(), number);
            if (head == null) {
                throw new ErrsException.NotFound(
                        "estimate not found: " + number);
            }
            long estimateId = EngineDb.querySingle(conn,
                    "SELECT estimate_id FROM estimates"
                    + " WHERE shop_id = ? AND estimate_number = ?",
                    rs -> rs.getLong(1), shopId(), number);
            List<Map<String, Object>> lines = EngineDb.queryList(conn,
                    "SELECT line_kind, description, quantity, unit_price,"
                    + " ROUND(quantity * unit_price, 2) FROM estimate_lines"
                    + " WHERE estimate_id = ? ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = row(rs.getString(2),
                                rs.getBigDecimal(3),
                                rs.getBigDecimal(4),
                                rs.getBigDecimal(5));
                        m.put("kind", rs.getString(1));
                        return m;
                    },
                    estimateId);
            Map<String, Object> doc = base(conn, "ESTIMATE",
                    "Estimate #", "Created:");
            doc.put("docNumber", head.get("docNumber"));
            doc.put("docDate", head.get("docDate"));
            doc.put("status", head.get("status"));
            doc.put("customer", head.get("customer"));
            doc.put("customerAddress", head.get("customerAddress"));
            doc.put("vehicle", head.get("vehicle"));
            doc.put("sections", lineSections(lines));
            BigDecimal sum = BigDecimal.ZERO;
            for (Map<String, Object> l : lines) {
                sum = sum.add((BigDecimal) l.get("amountNum"));
            }
            List<Map<String, Object>> totals = new ArrayList<>();
            totals.add(total("Subtotal", money(sum)));
            totals.add(total("Estimate total", money(sum)));
            doc.put("totals", totals);
            return doc;
        });
    }

    /** Legacy rptMechWorkSheetPartsLabor document (rep_mechsheet):
     *  the With P/L / With Out P/L mechanic worksheet for one work
     *  order. The optional mech filter (employee id or name) narrows
     *  the labor lines to one mechanic (legacy Mech dropdown). */
    public Map<String, Object> worksheet(String woNumber,
                                         boolean withProfitLoss,
                                         String mech) {
        return reports.engines().engine().readTx(conn -> {
            Map<String, Object> head = EngineDb.querySingle(conn,
                    "SELECT w.work_order_number, w.status,"
                    + " w.created_at, w.complaint,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))) AS customer,"
                    + vehicleExpr("a") + " AS vehicle"
                    + " FROM work_orders w"
                    + " JOIN customers c ON c.customer_id = w.customer_id"
                    + " LEFT JOIN assets a ON a.asset_id = w.asset_id"
                    + " WHERE w.shop_id = ? AND w.work_order_number = ?"
                    + " AND w.deleted_at IS NULL",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("docNumber", rs.getString(1));
                        m.put("status", rs.getString(2));
                        m.put("docDate", rs.getString(3));
                        m.put("complaint", rs.getString(4));
                        m.put("customer", rs.getString(5));
                        m.put("vehicle", rs.getString(6));
                        return m;
                    }, shopId(), woNumber);
            if (head == null) {
                throw new ErrsException.NotFound(
                        "work order not found: " + woNumber);
            }
            long woId = EngineDb.querySingle(conn,
                    "SELECT work_order_id FROM work_orders"
                    + " WHERE shop_id = ? AND work_order_number = ?"
                    + " AND deleted_at IS NULL",
                    rs -> rs.getLong(1), shopId(), woNumber);

            List<Map<String, Object>> sections = new ArrayList<>();
            List<Map<String, Object>> parts = EngineDb.queryList(conn,
                    "SELECT description, quantity, unit_price,"
                    + " ROUND(quantity * unit_price, 2)"
                    + (withProfitLoss ? ", unit_cost,"
                        + " ROUND(quantity * unit_cost, 2)" : "")
                    + " FROM work_order_parts WHERE work_order_id = ?"
                    + " ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = row(rs.getString(1),
                                rs.getBigDecimal(2),
                                rs.getBigDecimal(3),
                                rs.getBigDecimal(4));
                        if (withProfitLoss) {
                            m.put("costText",
                                    money(rs.getBigDecimal(5)));
                            m.put("costTotalText",
                                    money(rs.getBigDecimal(6)));
                            m.put("costNum",
                                    rs.getBigDecimal(6) == null
                                            ? BigDecimal.ZERO
                                            : rs.getBigDecimal(6));
                        }
                        return m;
                    }, woId);
            sections.add(section("Parts", partColumns(withProfitLoss),
                    parts));
            List<Object> laborArgs = new ArrayList<>();
            laborArgs.add(woId);
            laborArgs.addAll(mechArgs(mech));
            List<Map<String, Object>> labor = EngineDb.queryList(conn,
                    "SELECT wl.description, wl.estimated_hours,"
                    + " wl.hourly_rate,"
                    + " ROUND(COALESCE(wl.estimated_hours, 0)"
                    + " * wl.hourly_rate, 2)"
                    + " FROM work_order_labor wl"
                    + " LEFT JOIN employees e ON e.employee_id ="
                    + " wl.employee_id"
                    + " WHERE wl.work_order_id = ?"
                    + mechClause(mech)
                    + " ORDER BY wl.line_number",
                    rs -> row(rs.getString(1), rs.getBigDecimal(2),
                            rs.getBigDecimal(3), rs.getBigDecimal(4)),
                    laborArgs.toArray());
            sections.add(section("Labor", laborColumns(), labor));

            Map<String, Object> doc = base(conn,
                    "MECHANIC WORK SHEET", "WO #", "Opened:");
            doc.put("docNumber", head.get("docNumber"));
            doc.put("docDate", head.get("docDate"));
            doc.put("status", head.get("status"));
            doc.put("customer", head.get("customer"));
            doc.put("customerAddress", "");
            doc.put("vehicle", head.get("vehicle"));
            doc.put("sections", sections);

            BigDecimal partsTotal = BigDecimal.ZERO;
            BigDecimal partsCost = BigDecimal.ZERO;
            for (Map<String, Object> p : parts) {
                partsTotal = partsTotal.add((BigDecimal) p.get("amountNum"));
                if (withProfitLoss) {
                    partsCost = partsCost.add((BigDecimal) p.get("costNum"));
                }
            }
            BigDecimal laborTotal = BigDecimal.ZERO;
            for (Map<String, Object> l : labor) {
                laborTotal = laborTotal.add((BigDecimal) l.get("amountNum"));
            }
            List<Map<String, Object>> totals = new ArrayList<>();
            totals.add(total("Labor", money(laborTotal)));
            totals.add(total("Parts", money(partsTotal)));
            totals.add(total("Total",
                    money(laborTotal.add(partsTotal))));
            if (withProfitLoss) {
                totals.add(total("Parts cost", money(partsCost)));
                totals.add(total("Parts profit",
                        money(partsTotal.subtract(partsCost))));
            }
            doc.put("totals", totals);
            return doc;
        });
    }

    // -- shared pieces ------------------------------------------------

    /** Document family for a reportId (kb/16 single-record legacy
     *  documents); null for every list family. Used by both the
     *  print-page and the PDF route so they can never drift. */
    public static String docKindOf(String reportId) {
        return switch (reportId) {
            case "wo-invoice" -> "invoice";
            case "wo-estimate" -> "estimate";
            case "mech-worksheet" -> "worksheet";
            default -> null;
        };
    }

    /** Request-parameter key that selects the record for a doc kind. */
    public static String recordKeyOf(String docKind) {
        return "worksheet".equals(docKind) ? "wo" : docKind;
    }

    /** Family row key carrying the record number for a doc kind —
     *  distinct from {@link #recordKeyOf}, which names the request
     *  parameter. */
    public static String rowKeyOf(String docKind) {
        return switch (docKind) {
            case "invoice" -> "invoiceNumber";
            case "estimate" -> "estimateNumber";
            default -> "woNumber";
        };
    }

    /** Trimmed filter value; null when absent or blank. */
    public static String filterText(Map<String, Object> filters,
                                    String key) {
        Object v = filters.get(key);
        if (v == null) {
            return null;
        }
        String s = v.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private long shopId() {
        return reports.engines().engine().config().shopId();
    }

    private long invoiceIdOf(Connection conn, String number)
            throws java.sql.SQLException {
        return EngineDb.querySingle(conn,
                "SELECT invoice_id FROM invoices"
                + " WHERE shop_id = ? AND invoice_number = ?",
                rs -> rs.getLong(1), shopId(), number);
    }

    private Map<String, Object> base(Connection conn, String title,
                                     String docLabel,
                                     String docDateLabel)
            throws java.sql.SQLException {
        Map<String, Object> shop = EngineDb.queryRow(conn,
                "SELECT name, address_line1, address_line2, city,"
                + " region, postal_code, phone FROM shops"
                + " WHERE shop_id = ?", shopId());
        if (shop == null) {
            throw new ErrsException.NotFound("shop not found");
        }
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("name", shop.get("name"));
        identity.put("address1", shop.get("address_line1"));
        identity.put("address2", shop.get("address_line2"));
        identity.put("city", shop.get("city"));
        identity.put("region", shop.get("region"));
        identity.put("postal", shop.get("postal_code"));
        identity.put("phone", shop.get("phone"));
        Map<String, String> prefs = ShopPreferences.read(conn, shopId(),
                true).values();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("title", title);
        doc.put("docLabel", docLabel);
        doc.put("docDateLabel", docDateLabel);
        doc.put("shop", identity);
        doc.put("signature",
                !"false".equals(prefs.get("printSignature")));
        return doc;
    }

    /** Vehicle expression: year make model / unit number. */
    private static String vehicleExpr(String alias) {
        return "TRIM(CONCAT_WS(' ', "
                + (alias == null ? "a" : alias) + ".model_year,"
                + " " + (alias == null ? "a" : alias) + ".manufacturer,"
                + " " + (alias == null ? "a" : alias) + ".model, "
                + (alias == null ? "a" : alias) + ".unit_number))";
    }

    private static Map<String, Object> row(String description,
                                           BigDecimal qty,
                                           BigDecimal price,
                                           BigDecimal amount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("description", description == null ? "" : description);
        m.put("qty", qty == null ? "" : qty.stripTrailingZeros()
                .toPlainString());
        m.put("priceText", money(price));
        m.put("amountText", money(amount));
        m.put("amountNum", amount == null ? BigDecimal.ZERO : amount);
        return m;
    }

    private static List<Map<String, Object>> lineSections(
            List<Map<String, Object>> lines) {
        List<Map<String, Object>> sections = new ArrayList<>();
        String[] kinds = {"part", "labor", "sublet", "fee", "discount"};
        String[] titles = {"Parts", "Labor", "Sublet", "Other charges"};
        for (int k = 0; k < kinds.length; k++) {
            List<Map<String, Object>> group = new ArrayList<>();
            for (Map<String, Object> l : lines) {
                if (kinds[k].equals(l.get("kind"))) {
                    group.add(l);
                }
            }
            if (!group.isEmpty()) {
                sections.add(section(titles[k],
                        lineColumns(), group));
            }
        }
        return sections;
    }

    private static List<Map<String, Object>> lineColumns() {
        return List.of(
                col("description", "Description", false),
                col("qty", "Qty", true),
                col("priceText", "Unit price", true),
                col("amountText", "Amount", true));
    }

    private static List<Map<String, Object>> partColumns(
            boolean withPL) {
        List<Map<String, Object>> cols = new ArrayList<>(List.of(
                col("description", "Description", false),
                col("qty", "Qty", true),
                col("priceText", "Unit price", true),
                col("amountText", "Amount", true)));
        if (withPL) {
            cols.add(col("costText", "Unit cost", true));
            cols.add(col("costTotalText", "Cost", true));
        }
        return cols;
    }

    private static List<Map<String, Object>> laborColumns() {
        return List.of(
                col("description", "Description", false),
                col("qty", "Hours", true),
                col("priceText", "Rate", true),
                col("amountText", "Amount", true));
    }

    private static Map<String, Object> col(String key, String label,
                                           boolean num) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("num", num);
        return m;
    }

    private static Map<String, Object> section(String title,
                                               List<Map<String, Object>> columns,
                                               List<Map<String, Object>> rows) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("columns", columns);
        m.put("rows", rows);
        return m;
    }

    private static Map<String, Object> total(String label,
                                             String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("value", value);
        return m;
    }

    private static String mechClause(String mech) {
        if (mech == null || mech.isBlank()) {
            return "";
        }
        return " AND (e.employee_id = ? OR"
                + " TRIM(CONCAT(e.first_name, ' ', e.last_name)) = ?)";
    }

    private static List<Object> mechArgs(String mech) {
        List<Object> args = new ArrayList<>();
        if (mech != null && !mech.isBlank()) {
            args.add(mech);
            args.add(mech);
        }
        return args;
    }

    private static boolean blank(Object v) {
        return v == null || v.toString().isBlank();
    }

    private static String money(Object v) {
        if (v == null) {
            return "";
        }
        if (v instanceof BigDecimal b) {
            return MONEY.format(b.setScale(2, RoundingMode.HALF_UP));
        }
        return v.toString();
    }
}