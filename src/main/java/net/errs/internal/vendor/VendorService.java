package net.errs.internal.vendor;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.engine.EngineDb;
import net.errs.common.web.ListGrid;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import org.springframework.stereotype.Service;

/**
 * Vendor master data (legacy tblVendors -> vendors). Read-only financial
 * views come from the engine (ApService.vendorBalance); this service never
 * mutates financial records.
 */
@Service
public class VendorService {

    private final DataSource ds;
    private final EngineHolder engines;

    public VendorService(DataSource ds, EngineHolder engines) {
        this.ds = ds;
        this.engines = engines;
    }

    public record VendorRow(long id, String code, String name,
                            String contact, String phone, String email,
                            String addressLine1, String addressLine2,
                            String city, String region, String postalCode,
                            String notes, boolean active,
                            BigDecimal balance) {}

    private static final String FIELDS =
            "SELECT vendor_id, COALESCE(vendor_code, ''), name,"
            + " COALESCE(contact_name, ''), COALESCE(phone, ''),"
            + " COALESCE(email, ''), COALESCE(address_line1, ''),"
            + " COALESCE(address_line2, ''), COALESCE(city, ''),"
            + " COALESCE(region, ''), COALESCE(postal_code, ''),"
            + " COALESCE(notes, ''), active FROM vendors";

    /** Search grid rows with the engine-derived open balance per vendor. */
    public List<VendorRow> list(String q, int page, int size) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            List<VendorRow> base = EngineDb.queryList(c,
                    FIELDS + " WHERE vendor_code LIKE ? OR name LIKE ?"
                    + " OR phone LIKE ? ORDER BY vendor_id"
                    + " LIMIT ? OFFSET ?",
                    VendorService::baseRow, like, like, like, size,
                    (long) Math.max(0, page) * size);
            return withBalances(base);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor list failed", e);
        }
    }

    public List<ListGrid.Column> listColumns() {
        return List.of(
                new ListGrid.Column("code","Code","text","COALESCE(v.vendor_code,'')"),
                new ListGrid.Column("name","Name","text","v.name"),
                new ListGrid.Column("contact","Contact","text","COALESCE(v.contact_name,'')"),
                new ListGrid.Column("phone","Phone","text","COALESCE(v.phone,'')"),
                new ListGrid.Column("city","City","text","COALESCE(v.city,'')"),
                new ListGrid.Column("active","Active","text","CASE WHEN v.active THEN 'YES' ELSE 'NO' END"),
                new ListGrid.Column("balance","Open Balance","number",
                        net.errs.engine.ap.ApService.vendorBalanceSql("v.vendor_id",engines.engine().config().shopId())));
    }

    public ListGrid.Page<VendorRow> gridPage(String q,int page,int size,Map<String,String> form) {
        int limit = ListGrid.size(size);
        var columns = listColumns();
        var sort = ListGrid.sort(form,columns,"name");
        var filters = ListGrid.filters(form,columns);
        String order = ListGrid.orderBy(columns,sort,"v.vendor_id");
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String predicate = " WHERE (COALESCE(v.vendor_code,'') LIKE ? OR v.name LIKE ?"
                + " OR COALESCE(v.phone,'') LIKE ?)" + filters.sql();
        var args = new java.util.ArrayList<Object>(List.of(like,like,like));
        args.addAll(filters.args());
        String balance = columns.get(columns.size()-1).sql();
        return new EngineDb(ds).inTx(conn -> {
            Long n = EngineDb.querySingle(conn,"SELECT COUNT(*) FROM vendors v" + predicate,
                    rs -> rs.getLong(1),args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page,total,limit);
            var params = new java.util.ArrayList<>(args);
            params.add(limit); params.add((long)(actual-1)*limit);
            String select = "SELECT v.vendor_id,COALESCE(v.vendor_code,''),v.name,"
                    + " COALESCE(v.contact_name,''),COALESCE(v.phone,''),COALESCE(v.email,''),"
                    + " COALESCE(v.address_line1,''),COALESCE(v.address_line2,''),COALESCE(v.city,''),"
                    + " COALESCE(v.region,''),COALESCE(v.postal_code,''),COALESCE(v.notes,''),v.active,"
                    + balance;
            var rows = EngineDb.queryList(conn,select
                    + " FROM (SELECT v.* FROM vendors v" + predicate + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?) v ORDER BY " + order,
                    rs -> new VendorRow(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),
                            rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),
                            rs.getString(9),rs.getString(10),rs.getString(11),rs.getString(12),
                            rs.getBoolean(13),rs.getBigDecimal(14)),params.toArray());
            return new ListGrid.Page<>(rows,total,actual,limit);
        });
    }

    public long count(String q) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendors"
                    + " WHERE vendor_code LIKE ? OR name LIKE ?"
                    + " OR phone LIKE ?", rs -> rs.getLong(1),
                    like, like, like);
            return n == null ? 0 : n;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor count failed", e);
        }
    }

    public VendorRow get(long id) {
        try (Connection c = ds.getConnection()) {
            VendorRow row = EngineDb.querySingle(c,
                    FIELDS + " WHERE vendor_id = ?",
                    VendorService::baseRow, id);
            if (row == null) {
                throw new ErrsException.NotFound("vendor not found: " + id);
            }
            return withBalances(List.of(row)).get(0);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor get failed", e);
        }
    }

    /** Engine-owned open balance (bills minus allocations/payments). */
    public BigDecimal balance(long vendorId) {
        requireExists(vendorId);
        return engines.engine().readTx(
                c -> engines.engine().ap().vendorBalance(c, vendorId));
    }

    private List<VendorRow> withBalances(List<VendorRow> rows) {
        return engines.engine().readTx(conn -> {
            List<VendorRow> out = new java.util.ArrayList<>();
            for (VendorRow r : rows) {
                out.add(new VendorRow(r.id(), r.code(), r.name(),
                        r.contact(), r.phone(), r.email(),
                        r.addressLine1(), r.addressLine2(), r.city(),
                        r.region(), r.postalCode(), r.notes(), r.active(),
                        engines.engine().ap().vendorBalance(conn, r.id())));
            }
            return out;
        });
    }

    /** Creates a vendor; name required, duplicate code -> Duplicate. */
    public long create(Map<String, String> f) {
        VendorFields v = fields(f);
        try (Connection c = ds.getConnection()) {
            return insert(c, v);
        } catch (SQLException e) {
            throw sql(e, "vendor insert failed");
        }
    }

    public void update(long id, Map<String, String> f) {
        VendorFields v = fields(f);
        get(id);
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "UPDATE vendors SET vendor_code = ?, name = ?,"
                    + " contact_name = ?, phone = ?, email = ?,"
                    + " address_line1 = ?, address_line2 = ?, city = ?,"
                    + " region = ?, postal_code = ?, country_code = ?,"
                    + " notes = ?, active = ? WHERE vendor_id = ?",
                    v.code(), v.name(), v.contact(), v.phone(), v.email(),
                    v.line1(), v.line2(), v.city(), v.region(), v.postal(),
                    v.country(), v.notes(), v.active(), id);
        } catch (SQLException e) {
            throw sql(e, "vendor update failed");
        }
    }

    /** Checkbox/JSON boolean: the page form posts "on" when checked
     *  and omits the field when not; JSON clients post "true"/"false".
     *  Anything explicitly false-ish (or absent) is inactive. */
    static boolean activeFlag(Map<String, String> f) {
        String v = f.get("active");
        if (v == null) {
            return false;
        }
        String t = v.trim().toLowerCase();
        return !(t.isEmpty() || t.equals("false") || t.equals("off")
                || t.equals("0") || t.equals("no"));
    }

    private long insert(Connection c, VendorFields v) throws SQLException {
        return EngineDb.insertReturnKey(c,
                "INSERT INTO vendors (vendor_code, name, contact_name,"
                + " phone, email, address_line1, address_line2, city,"
                + " region, postal_code, country_code, notes, active)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                v.code(), v.name(), v.contact(), v.phone(), v.email(),
                v.line1(), v.line2(), v.city(), v.region(), v.postal(),
                v.country(), v.notes(), v.active());
    }

    /** Open + paid bills of a vendor with derived paid/balance and age. */
    public List<Map<String, Object>> bills(long vendorId) {
        requireExists(vendorId);
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT b.vendor_bill_id, COALESCE(b.vendor_invoice_number, ''),"
                    + " COALESCE(CONCAT('', b.bill_date), ''), COALESCE(CONCAT('', b.due_date), ''),"
                    + " b.status, b.total_amount,"
                    + " COALESCE((SELECT SUM(a.amount)"
                    + " FROM vendor_payment_allocations a"
                    + " WHERE a.vendor_bill_id = b.vendor_bill_id), 0),"
                    + " TIMESTAMPDIFF(DAY, DATE(b.bill_date), CURDATE())"
                    + " FROM vendor_bills b WHERE b.vendor_id = ?"
                    + " ORDER BY b.vendor_bill_id DESC",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        BigDecimal total = rs.getBigDecimal(6);
                        BigDecimal paid = rs.getBigDecimal(7);
                        m.put("id", rs.getLong(1));
                        m.put("invoiceNumber", rs.getString(2));
                        m.put("billDate", rs.getString(3));
                        m.put("dueDate", rs.getString(4));
                        m.put("status", rs.getString(5));
                        m.put("total", total);
                        m.put("paid", paid);
                        m.put("balance", Money.nz(total).subtract(paid));
                        m.put("ageDays", rs.getObject(8));
                        return m;
                    }, vendorId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor bills failed", e);
        }
    }

    /** Payment history of a vendor (newest first). */
    public List<Map<String, Object>> payments(long vendorId) {
        requireExists(vendorId);
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT vendor_payment_id, amount, paid_at,"
                    + " payment_method, COALESCE(reference, '')"
                    + " FROM vendor_payments WHERE vendor_id = ?"
                    + " ORDER BY vendor_payment_id DESC LIMIT 100",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("amount", rs.getBigDecimal(2));
                        m.put("paidAt", rs.getString(3));
                        m.put("method", rs.getString(4));
                        m.put("reference", rs.getString(5));
                        return m;
                    }, vendorId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor payments failed", e);
        }
    }

    /** Vendor-part catalog (legacy tblPartsAltVendors parity, read-only). */
    public List<Map<String, Object>> catalog(long vendorId) {
        requireExists(vendorId);
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT vp.vendor_part_id, p.part_number,"
                    + " p.description, COALESCE(vp.vendor_part_number, ''),"
                    + " vp.last_unit_cost FROM vendor_parts vp"
                    + " JOIN parts p ON p.part_id = vp.part_id"
                    + " WHERE vp.vendor_id = ? ORDER BY p.part_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("partNumber", rs.getString(2));
                        m.put("description", rs.getString(3));
                        m.put("vendorPartNumber", rs.getString(4));
                        m.put("lastUnitCost", rs.getBigDecimal(5));
                        return m;
                    }, vendorId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor catalog failed", e);
        }
    }

    /** Vendor picker for forms/dropdowns. */
    public List<Map<String, Object>> pick(int limit) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT vendor_id, COALESCE(vendor_code, ''), name"
                    + " FROM vendors ORDER BY name LIMIT ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("code", rs.getString(2));
                        m.put("name", rs.getString(3));
                        return m;
                    }, limit);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor pick failed", e);
        }
    }

    public void requireExists(long vendorId) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendors WHERE vendor_id = ?",
                    rs -> rs.getLong(1), vendorId);
            if (n == null || n == 0) {
                throw new ErrsException.NotFound(
                        "vendor not found: " + vendorId);
            }
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor lookup failed", e);
        }
    }

    private static VendorRow baseRow(java.sql.ResultSet rs)
            throws SQLException {
        return new VendorRow(rs.getLong(1), rs.getString(2),
                rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getString(11),
                rs.getString(12), rs.getBoolean(13), BigDecimal.ZERO);
    }

    /** Edge-normalized vendor fields: blank() trims, cap() enforces the
     *  schema widths (identical in errs_db_2 and portable-v1.sql). One
     *  normalization shared by create/update so the edge cannot drift
     *  between the two statements (FX-sweep-parts F4). */
    private record VendorFields(String code, String name, String contact,
                                String phone, String email, String line1,
                                String line2, String city, String region,
                                String postal, String country, String notes,
                                boolean active) {}

    private static VendorFields fields(Map<String, String> f) {
        String country = f.get("countryCode");
        return new VendorFields(
                cap(blank(f.get("vendorCode")), 100, "vendor code"),
                cap(name(f.get("name")), 200, "vendor name"),
                cap(blank(f.get("contactName")), 200, "contact name"),
                cap(blank(f.get("phone")), 40, "phone"),
                cap(blank(f.get("email")), 254, "email"),
                cap(blank(f.get("addressLine1")), 200, "address line 1"),
                cap(blank(f.get("addressLine2")), 200, "address line 2"),
                cap(blank(f.get("city")), 100, "city"),
                cap(blank(f.get("region")), 100, "region"),
                cap(blank(f.get("postalCode")), 20, "postal code"),
                // char(2) NOT NULL DEFAULT 'US': an explicit null falls
                // back to the column default instead of a 1048 500.
                cap(country == null ? "US" : country, 2, "country code"),
                blank(f.get("notes")),
                activeFlag(f));
    }

    /** FX-sweep-parts F4: exactly-at-width is accepted; over-width is a
     *  Validation (MariaDB strict mode would raise 1406 -> Invariant).
     *  Caps the normalized (trimmed) value. */
    private static String cap(String s, int max, String field) {
        if (s != null && s.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return s;
    }

    private static ErrsException sql(SQLException e, String what) {
        if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
            return new ErrsException.Duplicate(
                    "vendor code already exists (unique vendor_code)");
        }
        return new ErrsException.Invariant(what, e);
    }

    private static String blank(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private static String name(String s) {
        String v = blank(s);
        if (v == null) {
            throw new ErrsException.Validation("vendor name required");
        }
        return v;
    }
}