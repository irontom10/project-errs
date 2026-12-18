package net.errs.internal.customer;

import java.sql.Connection;
import java.sql.Date;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.common.web.ListGrid;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Customer master data: header, contacts, addresses. Read-only balance
 * views come from the engine (ArService.customerBalance); this service
 * never mutates financial records.
 */
@Service
public class CustomerService {

    /** customers.notes / customers.internal_comments are TEXT:
     *  65535 BYTES under utf8mb4 — the only customer-domain columns
     *  without a QA-7 width cap before fx-fix-oc-notes-width. */
    private static final int NOTES_MAX = 65535;

    private final DataSource ds;

    public CustomerService(DataSource ds) {
        this.ds = ds;
    }

    public record CustomerRow(long id, String kind, String company,
                              String first, String last, String since,
                              String creditLimit, boolean taxExempt,
                              String taxRef, String notes,
                              String internalComments,
                              String customerType, String customerSource,
                              String spouse, String address, String city,
                              String region, String postal, String phone,
                              String email) {}

    /** Legacy sort whitelist (frmCustomerList "Sort Customers by"). */
    private static String orderBy(String sort) {
        switch (sort == null ? "" : sort) {
            case "company": return " ORDER BY c.company_name, c.customer_id";
            case "id": return " ORDER BY c.customer_id DESC";
            case "since": return " ORDER BY c.customer_since DESC";
            default: return " ORDER BY c.last_name, c.customer_id";
        }
    }

    public List<CustomerRow> list(String q, String sort, int page,
                                  int size) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String addr = " COALESCE((SELECT a.%s FROM customer_addresses a"
                + " WHERE a.customer_id = c.customer_id ORDER BY"
                + " (a.address_kind = 'billing') DESC, a.address_id LIMIT 1),"
                + " '')";
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT c.customer_id, c.customer_kind,"
                    + " COALESCE(c.company_name, ''), COALESCE(c.first_name, ''),"
                    + " COALESCE(c.last_name, ''), COALESCE(CONCAT('', c.customer_since), ''),"
                    + " COALESCE(CONCAT('', c.credit_limit), ''), c.tax_exempt,"
                    + " COALESCE(c.tax_exemption_reference, ''),"
                    + " COALESCE(c.notes, ''), COALESCE(c.internal_comments, ''),"
                    + " COALESCE(c.customer_type, ''), COALESCE(c.customer_source, ''),"
                    + " '' AS spouse,"
                    + String.format(addr, "address_line1") + ","
                    + String.format(addr, "city") + ","
                    + String.format(addr, "region") + ","
                    + String.format(addr, "postal_code") + ","
                    + " COALESCE((SELECT p.phone FROM customer_contacts p"
                    + " WHERE p.customer_id = c.customer_id AND p.is_primary = TRUE"
                    + " LIMIT 1), '')"
                    + ","
                    + " COALESCE((SELECT p.email FROM customer_contacts p"
                    + " WHERE p.customer_id = c.customer_id AND p.is_primary = TRUE"
                    + " LIMIT 1), '')"
                    + " FROM customers c"
                    + " WHERE c.deleted_at IS NULL"
                    + " AND (c.company_name LIKE ? OR c.last_name LIKE ?"
                    + " OR c.first_name LIKE ?" + phoneSearchPredicate()
                    + ")"
                    + orderBy(sort)
                    + " LIMIT ? OFFSET ?",
                    rs -> mapRow(rs),
                    like, like, like, like, size,
                    (long) Math.max(0, page) * size);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer list failed: " + e.getMessage(), e);
        }
    }

    private static String gridAddress(String field) {
        return "COALESCE((SELECT a." + field + " FROM customer_addresses a"
                + " WHERE a.customer_id=c.customer_id ORDER BY (a.address_kind='billing') DESC,"
                + " a.address_id LIMIT 1),'')";
    }

    /** Legacy frmCustomerSearchHistory ("Find Customer to View
     *  History", corpus 14775) filters by Company Name / Last Name /
     *  PhoneNumber fragments (corpus 82024, 83200, 84186: CompanyName
     *  Like, ContactLastName Like, PhoneNumber Like). The general
     *  search covers company/name; this closes the phone fragment
     *  against the contact phones. Shared by list() and gridPage();
     *  dialect-neutral on MySQL and H2 MODE=MySQL. */
    public static String phoneSearchPredicate() {
        return " OR EXISTS (SELECT 1 FROM customer_contacts ph"
                + " WHERE ph.customer_id = c.customer_id"
                + " AND ph.phone LIKE ?)";
    }

    private static String gridContact(String field) {
        return "COALESCE((SELECT p." + field + " FROM customer_contacts p"
                + " WHERE p.customer_id=c.customer_id AND p.is_primary=TRUE"
                + " ORDER BY p.contact_id LIMIT 1),'')";
    }

    public static List<ListGrid.Column> listColumns() {
        return List.of(
                new ListGrid.Column("kind","Type","text",
                        "CASE c.customer_kind WHEN 'person'"
                        + " THEN 'Person' ELSE 'Business' END"),
                new ListGrid.Column("first","First Name","text","COALESCE(c.first_name,'')"),
                new ListGrid.Column("last","Last Name","text","COALESCE(c.last_name,'')"),
                new ListGrid.Column("company","Company","text","COALESCE(c.company_name,'')"),
                new ListGrid.Column("address","Address","text",gridAddress("address_line1")),
                new ListGrid.Column("city","City","text",gridAddress("city")),
                new ListGrid.Column("region","State","text",gridAddress("region")),
                new ListGrid.Column("postal","ZIP","text",gridAddress("postal_code")),
                new ListGrid.Column("phone","Phone","text",gridContact("phone")),
                new ListGrid.Column("email","Email","text",gridContact("email")),
                new ListGrid.Column("since","Customer Since","date","c.customer_since"),
                new ListGrid.Column("credit","Credit Limit","number","c.credit_limit"));
    }

    public ListGrid.Page<CustomerRow> gridPage(String q, int page, int size,
                                               Map<String,String> form) {
        int limit = ListGrid.size(size);
        var columns = listColumns();
        var sort = ListGrid.sort(form,columns,"last");
        var filters = ListGrid.filters(form,columns);
        String order = ListGrid.orderBy(columns,sort,"c.customer_id");
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String predicate = " WHERE c.deleted_at IS NULL"
                + " AND (COALESCE(c.company_name,'') LIKE ? OR COALESCE(c.last_name,'') LIKE ?"
                + " OR COALESCE(c.first_name,'') LIKE ?" + phoneSearchPredicate()
                + ")" + filters.sql();
        var args = new java.util.ArrayList<Object>(
                List.of(like, like, like, like));
        args.addAll(filters.args());
        return new EngineDb(ds).inTx(conn -> {
            Long n = EngineDb.querySingle(conn,"SELECT COUNT(*) FROM customers c" + predicate,
                    rs -> rs.getLong(1),args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page,total,limit);
            var params = new java.util.ArrayList<>(args);
            params.add(limit); params.add((long)(actual-1)*limit);
            var rows = EngineDb.queryList(conn,
                    "SELECT c.customer_id,c.customer_kind,COALESCE(c.company_name,''),"
                    + " COALESCE(c.first_name,''),COALESCE(c.last_name,''),COALESCE(CONCAT('', c.customer_since),''),"
                    + " COALESCE(CONCAT('', c.credit_limit),''),c.tax_exempt,COALESCE(c.tax_exemption_reference,''),"
                    + " COALESCE(c.notes,''),COALESCE(c.internal_comments,''),COALESCE(c.customer_type,''),"
                    + " COALESCE(c.customer_source,''),'',"
                    + gridAddress("address_line1") + "," + gridAddress("city") + ","
                    + gridAddress("region") + "," + gridAddress("postal_code") + ","
                    + gridContact("phone") + "," + gridContact("email")
                    + " FROM (SELECT c.* FROM customers c" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?) c ORDER BY " + order,
                    CustomerService::mapRow,params.toArray());
            return new ListGrid.Page<>(rows,total,actual,limit);
        });
    }

    private static CustomerRow mapRow(java.sql.ResultSet rs)
            throws SQLException {
        return new CustomerRow(rs.getLong(1), rs.getString(2),
                rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getBoolean(8),
                rs.getString(9), rs.getString(10), rs.getString(11),
                rs.getString(12), rs.getString(13), rs.getString(14),
                rs.getString(15), rs.getString(16), rs.getString(17),
                rs.getString(18), rs.getString(19), rs.getString(20));
    }

    /** Legacy delete: soft-delete a customer (deleted_at). */
    public void softDelete(long id) {
        try (Connection c = ds.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(
                     "UPDATE customers SET deleted_at = NOW()"
                     + " WHERE customer_id = ? AND deleted_at IS NULL")) {
            ps.setLong(1, id);
            if (ps.executeUpdate() == 0) {
                throw new ErrsException.NotFound(
                        "customer not found: " + id);
            }
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer delete failed: " + e.getMessage(), e);
        }
    }

    public long count(String q) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM customers WHERE deleted_at IS NULL"
                    + " AND (company_name LIKE ? OR last_name LIKE ?"
                    + " OR first_name LIKE ?)", rs -> rs.getLong(1),
                    like, like, like);
            return n == null ? 0 : n;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer count failed: " + e.getMessage(), e);
        }
    }

    public CustomerRow get(long id) {
        try (Connection c = ds.getConnection()) {
            CustomerRow row = EngineDb.querySingle(c,
                    "SELECT customer_id, customer_kind,"
                    + " COALESCE(company_name, ''), COALESCE(first_name, ''),"
                    + " COALESCE(last_name, ''), COALESCE(CONCAT('', customer_since), ''),"
                    + " COALESCE(CONCAT('', credit_limit), ''), tax_exempt,"
                    + " COALESCE(tax_exemption_reference, ''),"
                    + " COALESCE(notes, ''), COALESCE(internal_comments, ''),"
                    + " COALESCE(customer_type, ''), COALESCE(customer_source, '')"
                    + " FROM customers"
                    + " WHERE customer_id = ? AND deleted_at IS NULL",
                    rs -> new CustomerRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6),
                            rs.getString(7), rs.getBoolean(8),
                            rs.getString(9), rs.getString(10),
                            rs.getString(11), rs.getString(12),
                            rs.getString(13), "", "", "", "", "", "",
                            ""), id);
            if (row == null) {
                throw new ErrsException.NotFound(
                        "customer not found: " + id);
            }
            return row;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer get failed", e);
        }
    }

    /** Creates a customer; blank person AND company is rejected. */
    public long create(Map<String, String> f) {
        validate(f);
        // QA-7/F4: column-width caps at the edge (schema widths; both
        // profiles reject overlong text as a raw truncation error).
        String company = cap(blank(f.get("companyName")), 200,
                "company name");
        String first = cap(blank(f.get("firstName")), 100, "first name");
        String last = cap(blank(f.get("lastName")), 100, "last name");
        String taxRef = cap(blank(f.get("taxExemptionReference")), 100,
                "tax exemption reference");
        String custType = cap(blank(f.get("customerType")), 40,
                "customer type");
        String custSource = cap(blank(f.get("customerSource")), 64,
                "customer source");
        // FX-WO-AUX HANDOFF #1: the two TEXT columns count BYTES,
        // never characters — over-width input used to reach MySQL
        // strict mode and escape as Invariant 500.
        String notes = capText(blank(f.get("notes")), NOTES_MAX,
                "notes");
        String comments = capText(blank(f.get("internalComments")),
                NOTES_MAX, "internal comments");
        try (Connection c = ds.getConnection()) {
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name,"
                    + " first_name, last_name, customer_since, credit_limit,"
                    + " tax_exempt, tax_exemption_reference, notes,"
                    + " internal_comments, customer_type, customer_source)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    f.getOrDefault("customerKind", "business"),
                    company, first, last, date(f.get("customerSince")),
                    decimal(f.get("creditLimit")),
                    Boolean.parseBoolean(f.get("taxExempt")),
                    taxRef,
                    notes, comments,
                    custType, custSource);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer insert failed", e);
        }
    }

    public void update(long id, Map<String, String> f) {
        validate(f);
        get(id);
        String company = cap(blank(f.get("companyName")), 200,
                "company name");
        String first = cap(blank(f.get("firstName")), 100, "first name");
        String last = cap(blank(f.get("lastName")), 100, "last name");
        String taxRef = cap(blank(f.get("taxExemptionReference")), 100,
                "tax exemption reference");
        String custType = cap(blank(f.get("customerType")), 40,
                "customer type");
        String custSource = cap(blank(f.get("customerSource")), 64,
                "customer source");
        // Same TEXT byte cap on the update write path (fx-fix-oc-notes-width).
        String notes = capText(blank(f.get("notes")), NOTES_MAX,
                "notes");
        String comments = capText(blank(f.get("internalComments")),
                NOTES_MAX, "internal comments");
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "UPDATE customers SET customer_kind = ?,"
                    + " company_name = ?, first_name = ?, last_name = ?,"
                    + " customer_since = ?, credit_limit = ?, tax_exempt = ?,"
                    + " tax_exemption_reference = ?, notes = ?,"
                    + " internal_comments = ?, customer_type = ?,"
                    + " customer_source = ?"
                    + " WHERE customer_id = ?",
                    f.getOrDefault("customerKind", "business"),
                    company, first, last, date(f.get("customerSince")),
                    decimal(f.get("creditLimit")),
                    Boolean.parseBoolean(f.get("taxExempt")),
                    taxRef,
                    notes, comments,
                    custType, custSource, id);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer update failed", e);
        }
    }

    // ---- contacts / addresses --------------------------------------

    /** Alternate customer contacts (legacy tblCustomersAlt;
     *  qryCustomersAltCustomer / ~sq_cfrmCustomerAltSub datasheet —
     *  alt CompanyName, ContactFirstName & " " & ContactLastName as
     *  Name, PhoneNumber; migration 0023, imported from the MDB). */
    public List<Map<String, Object>> alts(long customerId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT alt_id, COALESCE(company_name, ''),"
                    + " TRIM(CONCAT(COALESCE(contact_first_name, ''), '',"
                    + " ' ', COALESCE(contact_last_name, ''))),"
                    + " COALESCE(phone_number, ''), vehicle_id"
                    + " FROM customer_alts WHERE customer_id = ?"
                    + " ORDER BY alt_id",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("company", rs.getString(2));
                        m.put("name", rs.getString(3));
                        m.put("phone", rs.getString(4));
                        m.put("vehicleId", rs.getObject(5));
                        return m;
                    }, customerId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer alts failed", e);
        }
    }

    public List<Map<String, Object>> contacts(long customerId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT contact_id, name, COALESCE(role_name, ''),"
                    + " COALESCE(email, ''), COALESCE(phone, ''), is_primary,"
                    + " COALESCE(notes, '') FROM customer_contacts"
                    + " WHERE customer_id = ? ORDER BY is_primary DESC,"
                    + " contact_id",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("name", rs.getString(2));
                        m.put("role", rs.getString(3));
                        m.put("email", rs.getString(4));
                        m.put("phone", rs.getString(5));
                        m.put("primary", rs.getBoolean(6));
                        m.put("notes", rs.getString(7));
                        return m;
                    }, customerId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("contacts failed", e);
        }
    }

    public void addContact(long customerId, Map<String, String> f) {
        String name = cap(blank(f.get("name")), 200, "contact name");
        if (name == null) {
            throw new ErrsException.Validation("contact name required");
        }
        String role = cap(blank(f.get("roleName")), 100, "role");
        String email = cap(blank(f.get("email")), 254, "email");
        String phone = cap(blank(f.get("phone")), 40, "phone");
        try (Connection c = ds.getConnection()) {
            // QA-7/F7-family: parent existence at the edge — a
            // well-formed but nonexistent customer used to surface as
            // the FK violation -> Invariant 500.
            requireRef(c, "customers", "customer_id", customerId,
                    "customer");
            EngineDb.exec(c,
                    "INSERT INTO customer_contacts (customer_id, name,"
                    + " role_name, email, phone, is_primary, notes)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                    customerId, name, role, email, phone,
                    Boolean.parseBoolean(f.get("primary")),
                    blank(f.get("notes")));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("contact insert failed", e);
        }
    }

    public void deleteContact(long contactId) {
        try (Connection c = ds.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM customer_contacts WHERE contact_id = ?")) {
            ps.setLong(1, contactId);
            requireDeleted(ps.executeUpdate(),
                    "contact not found: " + contactId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("contact delete failed", e);
        }
    }

    /** Parent-scoped delete: the contact must belong to customerId,
     *  so a stale/mismatched parent id 404s instead of deleting
     *  another customer's row. */
    public void deleteContact(long customerId, long contactId) {
        try (Connection c = ds.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM customer_contacts"
                     + " WHERE contact_id = ? AND customer_id = ?")) {
            ps.setLong(1, contactId);
            ps.setLong(2, customerId);
            requireDeleted(ps.executeUpdate(),
                    "contact not found: " + contactId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("contact delete failed", e);
        }
    }

    private static void requireDeleted(int rows, String notFound) {
        if (rows == 0) {
            throw new ErrsException.NotFound(notFound);
        }
    }

    public List<Map<String, Object>> addresses(long customerId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT address_id, address_kind, COALESCE(recipient, ''),"
                    + " address_line1, COALESCE(address_line2, ''),"
                    + " COALESCE(city, ''), COALESCE(region, ''),"
                    + " COALESCE(postal_code, ''), country_code"
                    + " FROM customer_addresses WHERE customer_id = ?"
                    + " ORDER BY address_kind",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("kind", rs.getString(2));
                        m.put("recipient", rs.getString(3));
                        m.put("line1", rs.getString(4));
                        m.put("line2", rs.getString(5));
                        m.put("city", rs.getString(6));
                        m.put("region", rs.getString(7));
                        m.put("postal", rs.getString(8));
                        m.put("country", rs.getString(9));
                        return m;
                    }, customerId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("addresses failed", e);
        }
    }

    public void addAddress(long customerId, Map<String, String> f) {
        String l1 = cap(blank(f.get("line1")), 200, "address line 1");
        String kind = f.getOrDefault("kind", "billing");
        if (l1 == null) {
            throw new ErrsException.Validation("address line 1 required");
        }
        if (!List.of("billing", "shipping", "service", "other")
                .contains(kind)) {
            throw new ErrsException.Validation(
                    "address kind must be billing/shipping/service/other");
        }
        String recipient = cap(blank(f.get("recipient")), 200,
                "recipient");
        String l2 = cap(blank(f.get("line2")), 200, "address line 2");
        String city = cap(blank(f.get("city")), 100, "city");
        String region = cap(blank(f.get("region")), 100, "region");
        String postal = cap(blank(f.get("postal")), 20, "postal code");
        String country = cap(f.getOrDefault("country", "US"), 2,
                "country code");
        try (Connection c = ds.getConnection()) {
            // QA-7/F7-family: parent existence at the edge (same
            // convention as addContact).
            requireRef(c, "customers", "customer_id", customerId,
                    "customer");
            EngineDb.exec(c,
                    "INSERT INTO customer_addresses (customer_id,"
                    + " address_kind, recipient, address_line1,"
                    + " address_line2, city, region, postal_code,"
                    + " country_code) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    customerId, kind, recipient, l1,
                    l2, city, region, postal, country);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("address insert failed", e);
        }
    }

    public void deleteAddress(long addressId) {
        try (Connection c = ds.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM customer_addresses WHERE address_id = ?")) {
            ps.setLong(1, addressId);
            requireDeleted(ps.executeUpdate(),
                    "address not found: " + addressId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("address delete failed", e);
        }
    }

    /** Parent-scoped delete: the address must belong to customerId
     *  (see {@link #deleteContact(long, long)}). */
    public void deleteAddress(long customerId, long addressId) {
        try (Connection c = ds.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM customer_addresses"
                     + " WHERE address_id = ? AND customer_id = ?")) {
            ps.setLong(1, addressId);
            ps.setLong(2, customerId);
            requireDeleted(ps.executeUpdate(),
                    "address not found: " + addressId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("address delete failed", e);
        }
    }

    private static void validate(Map<String, String> f) {
        String company = blank(f.get("companyName"));
        String last = blank(f.get("lastName"));
        String first = blank(f.get("firstName"));
        String kind = f.getOrDefault("customerKind", "business");
        if (!kind.equals("person") && !kind.equals("business")) {
            throw new ErrsException.Validation(
                    "customer kind must be person or business");
        }
        // A business carries the company; an individual carries the
        // person name. The forms hide the inapplicable fields per
        // kind; this is the server-side half of that rule. Extra
        // fields of the other kind are tolerated (legacy imported
        // rows may carry both) and are never silently dropped.
        if (kind.equals("business") && company == null) {
            throw new ErrsException.Validation(
                    "a business customer needs a company name");
        }
        if (kind.equals("person") && last == null && first == null) {
            throw new ErrsException.Validation(
                    "a person customer needs a first or last name");
        }
    }

    private static String blank(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private static Date date(String s) {
        // QA-7/F9: Boundary.date rejects garbage with a labelled 400;
        // the raw Date.valueOf used to throw an uncaught
        // IllegalArgumentException (500).
        return s == null || s.isBlank() ? null
                : Date.valueOf(net.errs.internal.util.Boundary
                        .date(s, "customerSince").toString());
    }

    private static java.math.BigDecimal decimal(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return new java.math.BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "credit limit must be numeric: " + s);
        }
    }

    /** QA-7/F4: optional text within the column width (same QA-3 cap);
     *  null passes through (blank already normalized). */
    private static String cap(String s, int max, String field) {
        if (s != null && s.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return s;
    }

    /** FX-WO-AUX HANDOFF #1: TEXT columns count BYTES (utf8mb4: up to
     *  3 per character), never characters — cap the encoded length;
     *  null passes through (house QA-3/F4 pattern, PurchasingService). */
    private static String capText(String s, int maxBytes, String field) {
        if (s != null && s.getBytes(
                java.nio.charset.StandardCharsets.UTF_8).length
                > maxBytes) {
            throw new ErrsException.Validation(
                    field + " too long (max " + maxBytes + " bytes)");
        }
        return s;
    }

    /** QA-7/F7-family: edge-validate an FK reference before write —
     *  mirrors the WorkOrderService/EmployeesService requireRef
     *  convention. Existence only. */
    private static void requireRef(Connection conn, String table,
            String pk, long id, String label) throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM " + table + " WHERE " + pk + " = ?",
                rs -> rs.getLong(1), id);
        if (n == null || n == 0) {
            throw new ErrsException.Validation(label + " not found");
        }
    }
}