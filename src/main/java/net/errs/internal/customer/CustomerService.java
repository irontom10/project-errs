package net.errs.internal.customer;

import java.sql.Connection;
import java.sql.Date;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Customer master data: header, contacts, addresses. Read-only balance
 * views come from the engine (ArService.customerBalance); this service
 * never mutates financial records.
 */
@Service
public class CustomerService {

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
                    + " OR c.first_name LIKE ?)"
                    + orderBy(sort)
                    + " LIMIT ? OFFSET ?",
                    rs -> mapRow(rs),
                    like, like, like, size, page * size);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer list failed: " + e.getMessage(), e);
        }
    }

    public static final List<net.errs.common.web.ListForm.Column> LIST_COLUMNS = List.of(
            new net.errs.common.web.ListForm.Column("customer","Customer","text"),
            new net.errs.common.web.ListForm.Column("company","Company","text"),
            new net.errs.common.web.ListForm.Column("address","Address","text"),
            new net.errs.common.web.ListForm.Column("city","City","text"),
            new net.errs.common.web.ListForm.Column("region","ST","text"),
            new net.errs.common.web.ListForm.Column("postal","ZIP","text"),
            new net.errs.common.web.ListForm.Column("phone","Phone","text"),
            new net.errs.common.web.ListForm.Column("email","Email","text"));
    public net.errs.common.web.ListForm.Result grid(net.errs.common.web.ListForm.Request request) {
        String addr = "(SELECT a.%s FROM customer_addresses a WHERE a.customer_id=c.customer_id ORDER BY (a.address_kind='billing') DESC,a.address_id LIMIT 1)";
        String contact = "(SELECT p.%s FROM customer_contacts p WHERE p.customer_id=c.customer_id AND p.is_primary=TRUE LIMIT 1)";
        String source = "SELECT c.customer_id AS internal_id, COALESCE(NULLIF(TRIM(CONCAT_WS(' ',c.first_name,c.last_name)),''),c.company_name,'') AS customer,"
                + " COALESCE(c.company_name,'') AS company,"
                + String.format(addr,"address_line1")+" AS address,"+String.format(addr,"city")+" AS city,"
                + String.format(addr,"region")+" AS region,"+String.format(addr,"postal_code")+" AS postal,"
                + String.format(contact,"phone")+" AS phone,"+String.format(contact,"email")+" AS email"
                + " FROM customers c WHERE c.deleted_at IS NULL";
        StringBuilder sql = new StringBuilder(" FROM ("+source+") listing WHERE 1=1");
        List<Object> args = new java.util.ArrayList<>();
        for(var column:LIST_COLUMNS) net.errs.common.web.ListForm.like(sql,args,column.key(),request.value(column.key()));
        if (!request.value("q").isBlank()) net.errs.common.web.ListForm.like(sql,args,"CONCAT_WS(' ',customer,company)",request.value("q"));
        return new EngineDb(ds).inTx(conn -> {
            long count = EngineDb.querySingle(conn,"SELECT COUNT(*)"+sql,rs->rs.getLong(1),args.toArray());
            request.checkExport(count);
            args.add(request.limit()); args.add(request.offset());
            var rows=EngineDb.queryList(conn,"SELECT *"+sql+" ORDER BY "+request.sort()+request.direction()+",internal_id LIMIT ? OFFSET ?",rs -> {
                List<String> cells=new java.util.ArrayList<>();
                for(var col:LIST_COLUMNS) cells.add(net.errs.common.web.ListForm.text(rs.getString(col.key())));
                return new net.errs.common.web.ListForm.Row("/customers/"+rs.getLong("internal_id"),"",cells);
            },args.toArray());
            return new net.errs.common.web.ListForm.Result(rows,count);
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
                throw new ErrsException.Validation(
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
        try (Connection c = ds.getConnection()) {
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name,"
                    + " first_name, last_name, customer_since, credit_limit,"
                    + " tax_exempt, tax_exemption_reference, notes,"
                    + " internal_comments, customer_type, customer_source)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    f.getOrDefault("customerKind", "business"),
                    blank(f.get("companyName")), blank(f.get("firstName")),
                    blank(f.get("lastName")), date(f.get("customerSince")),
                    decimal(f.get("creditLimit")),
                    Boolean.parseBoolean(f.get("taxExempt")),
                    blank(f.get("taxExemptionReference")),
                    blank(f.get("notes")),
                    blank(f.get("internalComments")),
                    blank(f.get("customerType")),
                    blank(f.get("customerSource")));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer insert failed", e);
        }
    }

    public void update(long id, Map<String, String> f) {
        validate(f);
        get(id);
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
                    blank(f.get("companyName")), blank(f.get("firstName")),
                    blank(f.get("lastName")), date(f.get("customerSince")),
                    decimal(f.get("creditLimit")),
                    Boolean.parseBoolean(f.get("taxExempt")),
                    blank(f.get("taxExemptionReference")),
                    blank(f.get("notes")),
                    blank(f.get("internalComments")),
                    blank(f.get("customerType")),
                    blank(f.get("customerSource")), id);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer update failed", e);
        }
    }

    // ---- contacts / addresses --------------------------------------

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
        String name = blank(f.get("name"));
        if (name.isEmpty()) {
            throw new ErrsException.Validation("contact name required");
        }
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "INSERT INTO customer_contacts (customer_id, name,"
                    + " role_name, email, phone, is_primary, notes)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                    customerId, name, blank(f.get("roleName")),
                    blank(f.get("email")), blank(f.get("phone")),
                    Boolean.parseBoolean(f.get("primary")),
                    blank(f.get("notes")));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("contact insert failed", e);
        }
    }

    public void deleteContact(long contactId) {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM customer_contacts"
                    + " WHERE contact_id = ?", contactId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("contact delete failed", e);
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
        String l1 = blank(f.get("line1"));
        String kind = f.getOrDefault("kind", "billing");
        if (l1.isEmpty()) {
            throw new ErrsException.Validation("address line 1 required");
        }
        if (!List.of("billing", "shipping", "service", "other")
                .contains(kind)) {
            throw new ErrsException.Validation(
                    "address kind must be billing/shipping/service/other");
        }
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "INSERT INTO customer_addresses (customer_id,"
                    + " address_kind, recipient, address_line1,"
                    + " address_line2, city, region, postal_code,"
                    + " country_code) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    customerId, kind, blank(f.get("recipient")), l1,
                    blank(f.get("line2")), blank(f.get("city")),
                    blank(f.get("region")), blank(f.get("postal")),
                    f.getOrDefault("country", "US"));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("address insert failed", e);
        }
    }

    public void deleteAddress(long addressId) {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM customer_addresses"
                    + " WHERE address_id = ?", addressId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("address delete failed", e);
        }
    }

    private static void validate(Map<String, String> f) {
        String company = blank(f.get("companyName"));
        String last = blank(f.get("lastName"));
        String first = blank(f.get("firstName"));
        if (company == null && last == null && first == null) {
            throw new ErrsException.Validation(
                    "customer needs a company name or a person name");
        }
        String kind = f.getOrDefault("customerKind", "business");
        if (!kind.equals("person") && !kind.equals("business")) {
            throw new ErrsException.Validation(
                    "customer kind must be person or business");
        }
    }

    private static String blank(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private static Date date(String s) {
        return s == null || s.isBlank() ? null : Date.valueOf(s);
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
}