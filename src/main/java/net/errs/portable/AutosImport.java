package net.errs.portable;

import com.healthmarketscience.jackcess.*;
import java.io.IOException;
import java.sql.*;
import java.util.*;
import static net.errs.engine.EngineDb.*;

/** Historical projections only. Never post an invoice, recompute a journal or import a login. */
final class AutosImport {
    record Mapping(String source, String key, String target, String id, Map<String,String> editable) {
        Mapping(String source, String key, String target, String id, String... columns) {
            this(source, key, target, id, new LinkedHashMap<>());
            for (int i=0; i<columns.length; i+=2) editable.put(columns[i], columns[i+1]);
        }
    }

    static final List<Mapping> TABLES = List.of(
        new Mapping("tblCustomers","CustomerID","customers","customer_id",
                "company_name","CompanyName","first_name","ContactFirstName","last_name","ContactLastName",
                "internal_comments","InternalComments","customer_type","TypeID","tax_exemption_reference","ResaleNo"),
        new Mapping("tblVehicles","Vehicle ID","assets","asset_id",
                "manufacturer","Make","model","Model","unit_number","VehicleTagID","vin","Vin","color","Color",
                "engine","Engine","transmission","Trans","license_plate","License","license_region","LicState","notes","Comments"),
        new Mapping("tblEmployees","EmployeeId","employees","employee_id","phone","OfficePhone"),
        new Mapping("tblVendors","VendorID","vendors","vendor_id",
                "vendor_code","VendorID","contact_name","ContactName","phone","Phone","email","email",
                "address_line1","Address","city","City","region","State","postal_code","Zip","notes","Comments"),
        new Mapping("tblParts","PartID","parts","part_id","sku","SKUNo","notes","Comments","tire_size","TireSize"),
        new Mapping("tblWorkorders","WorkorderID","work_orders","work_order_id",
                "complaint","Problem","recommendations","Recomandation","purchase_order_reference","PurchaseOrderNumber"),
        new Mapping("tblWOLabor","LaborID","work_order_labor","work_order_labor_id"),
        new Mapping("tblWOParts","WorkOrderPartID","work_order_parts","work_order_part_id"),
        new Mapping("tblCustomersAlt","AltCustomerID","customer_alts","customer_alt_id",
                "company_name","CompanyName","contact_first_name","ContactFirstName",
                "contact_last_name","ContactLastName","phone_number","PhoneNumber")
    );

    private final Connection c;
    private final String customerNames;
    private final long shopId;
    private final Map<String,Map<String,Long>> ids = new HashMap<>();
    private final Map<Long,Integer> lines = new HashMap<>();

    /** Default: legacy CompanyName is the company name (current
     *  behavior); 'person' treats a name without a contact as a
     *  person. The choice is offered at import time and persisted
     *  per shop (shop_preferences importCustomerNames). Shop-scoped
     *  rows (work orders) land under the portable baseline shop 1. */
    AutosImport(Connection c) { this(c, "company", 1); }

    AutosImport(Connection c, String customerNames) { this(c, customerNames, 1); }

    AutosImport(Connection c, String customerNames, long shopId) {
        this.c = c;
        this.customerNames = customerNames == null ? "company" : customerNames;
        this.shopId = shopId;
        if (!this.customerNames.equals("company")
                && !this.customerNames.equals("person")) {
            throw new IllegalArgumentException(
                    "customer names must be company or person");
        }
    }

    void read(Database db) throws SQLException, IOException {
        if (db.getFileFormat() != Database.FileFormat.V2000 && db.getFileFormat() != Database.FileFormat.V2003)
            throw new IOException("Expected a Jet 4 MDB");
        for (String name : db.getTableNames()) {
            if (db.getTableMetaData(name).isLinked()) throw new IOException("Linked table: " + name);
        }
        for (String name : List.of("tblCustomers","tblVehicles","tblWorkorders")) {
            if (db.getTable(name)==null) throw new IOException("Missing " + name);
        }
        exec(c,"INSERT INTO external_systems(external_system_id,system_code,display_name,system_kind)"
                +" VALUES(1,'autos2000','Autos2000','access')");
        for (Mapping m : TABLES) {
            lines.clear();
            var map = new HashMap<String,Long>();
            ids.put(m.target(),map);
            Table t = db.getTable(m.source());
            if (t == null) continue;
            if (t.getColumn(m.key()) == null) throw new IOException("Missing key for " + t.getName());
            int count = 0;
            for (Row row : t) {
                count++;
                String key = Objects.toString(row.get(m.key()),"");
                if (key.isBlank()) continue;
                Map<String,Object> fields = new LinkedHashMap<>();
                for (var col : m.editable().entrySet()) fields.put(col.getKey(),row.get(col.getValue()));
                if (!project(m.target(), key, row, fields)) continue;
                String sql = "INSERT INTO " + m.target() + "(" + String.join(",",fields.keySet())
                        + ") VALUES (" + String.join(",",Collections.nCopies(fields.size(),"?")) + ")";
                long id = insertReturnKey(c,sql,fields.values().toArray());
                if (map.put(key,id)!=null) throw new IOException("Duplicate key in " + t.getName());
                exec(c,"INSERT INTO external_record_links(external_system_id,entity_type,local_id,external_table,external_id)"
                        +" VALUES(1,?,?,?,?)",m.id().replaceFirst("_id$",""),id,m.source(),key);
                if (m.target().equals("assets") && ref("customers",row.get("CustomerID"))!=null)
                    exec(c,"INSERT INTO asset_customer_links(asset_id,customer_id) VALUES(?,?)",id,ref("customers",row.get("CustomerID")));
                if (m.target().equals("customers")) contact(id,row);
                if (m.target().equals("work_orders"))
                    exec(c,"INSERT INTO mdb_work_totals VALUES(?,?,?,?,?,?,?,?,?,?)",id,
                            row.get("WOLaborTotal"),row.get("WOPartsTotal"),row.get("WOSubletTotal"),
                            row.get("WOShopTotal"),row.get("WODisc"),row.get("WOSubTotal"),
                            row.get("WOTax"),row.get("WOTax2"),row.get("WOTotal"));
            }
            System.out.printf("%s: %d mapped, %d retained only in source%n",m.source(),map.size(),count-map.size());
        }
        for (String name : db.getTableNames())
            if (TABLES.stream().noneMatch(m -> m.source().equalsIgnoreCase(name)))
                System.out.printf("%s: %d retained only in source%n",name,db.getTable(name).getRowCount());
    }

    private void contact(long id, Row r) throws SQLException {
        if (r.get("PhoneNumber")!=null || r.get("EmailAddr")!=null)
            exec(c,"INSERT INTO customer_contacts(customer_id,name,phone,email,is_primary) VALUES(?,?,?,?,TRUE)",
                    id,Objects.toString(r.get("ContactFirstName"),""),r.get("PhoneNumber"),r.get("EmailAddr"));
        if (r.get("Address")!=null)
            exec(c,"INSERT INTO customer_addresses(customer_id,address_kind,address_line1,city,region,postal_code)"
                    +" VALUES(?,'billing',?,?,?,?)",id,r.get("Address"),r.get("City"),r.get("State"),r.get("PostalCode"));
    }

    private Long ref(String table, Object key) { return ids.get(table).get(Objects.toString(key,"")); }
    private static boolean yes(Row r,String field) { return Boolean.TRUE.equals(r.get(field)); }

    private boolean project(String table,String key,Row r,Map<String,Object> f) {
        switch (table) {
            case "customers" -> {
                String company = Objects.toString(r.get("CompanyName"), "")
                        .trim();
                boolean contact = !Objects.toString(r.get("ContactFirstName"), "")
                        .isBlank()
                        || !Objects.toString(r.get("ContactLastName"), "")
                                .isBlank();
                // company: a name makes a business, a blank name is a
                // person. person: only a name AND a contact make a
                // business — a lone name is the person.
                f.put("customer_kind",
                        customerNames.equals("person")
                                ? (!company.isBlank() && contact ? "business" : "person")
                                : (company.isBlank() ? "person" : "business"));
                f.put("customer_since",r.get("CustSince"));
                f.put("customer_source",r.get("SourceID"));
                f.put("tax_exempt",yes(r,"TaxExempt"));
            }
            case "assets" -> {
                String year = Objects.toString(r.get("Year"),"").trim();
                if (year.matches("[0-9]{4}")) f.put("model_year",Integer.valueOf(year));
                f.put("manufacture_date",r.get("ManufactureDate"));
            }
            case "employees" -> {
                f.put("employee_code",key);
                f.put("first_name",Objects.toString(r.get("Firstname"),""));
                f.put("last_name",Objects.toString(r.get("Lastname"),""));
                f.put("active",yes(r,"Active"));
            }
            case "vendors" -> f.put("name",Objects.toString(r.get("CompanyName"),key));
            case "parts" -> {
                f.put("part_number",key);
                f.put("description",Objects.toString(r.get("PartDescription"),""));
                f.put("stock_item",yes(r,"Stock"));
                f.put("is_tire",yes(r,"IsTire"));
                f.put("taxable",yes(r,"PartTaxable"));
                f.put("group_id",r.get("GroupID"));
            }
            case "work_orders" -> {
                Long customer = ref("customers",r.get("CustomerID"));
                String status = switch (Objects.toString(r.get("Status"),"")) {
                    case "Completed" -> yes(r,"Inprogress")?"in_progress":"completed";
                    case "In Work" -> "in_progress";
                    case "On Hold" -> "waiting";
                    default -> null;
                };
                if (status==null || customer==null || !key.matches("[1-9][0-9]{0,17}")) return false;
                f.put("work_order_id",Long.parseLong(key));
                f.put("work_order_number",key);
                f.put("shop_id",shopId);
                f.put("customer_id",customer);
                f.put("asset_id",ref("assets",r.get("VehicleID")));
                f.put("assigned_employee_id",ref("employees",r.get("EmployeeID")));
                f.put("status",status);
                f.put("legacy_status",r.get("Status"));
                f.put("legacy_type",r.get("Type"));
                f.put("tax_exempt",yes(r,"TaxExempt"));
                f.put("received_at",r.get("DateReceived"));
                f.put("required_at",r.get("DateRequired"));
                f.put("completed_at",r.get("DateFinished"));
                f.put("picked_up_at",r.get("DatePickedUp"));
                f.put("odometer_in",r.get("VehicleMilage"));
                f.put("odometer_out",r.get("VehicleMilageOut"));
            }
            case "work_order_labor","work_order_parts" -> {
                Long wo = ref("work_orders",r.get("WorkOrderID"));
                if (wo==null) return false;
                if (table.equals("work_order_parts")
                        && (r.get("Quantity")==null || r.get("Price")==null
                            || (r.get("Quantity") instanceof Number qn
                                && qn.doubleValue()==0))) {
                    // Null Quantity/Price were always skipped; zero
                    // quantity violates ck_wo_part_quantity (quantity
                    // <> 0) — the reference import (import_history.py)
                    // skips those rows and they stay in source.
                    // Negatives are returns and stay. Checked before
                    // the line counter so skips leave no line gap.
                    return false;
                }
                f.put("work_order_id",wo);
                f.put("line_number",lines.merge(wo,1,Integer::sum));
                if (table.equals("work_order_labor")) {
                    f.put("description",Objects.toString(r.get("Description"),""));
                    f.put("employee_id",ref("employees",r.get("EmployeeID")));
                    f.put("hourly_rate",Objects.toString(r.get("LaborRate"),"0"));
                    f.put("taxable",yes(r,"LaborTaxable"));
                    f.put("warranty",yes(r,"LWarranty"));
                    f.put("completed_at",r.get("LCompDate"));
                    // 0023: the commission flag/date the legacy
                    // qryEmpComLabor filters by (LComp=-1 AND LCompDate
                    // Between; kb/05-query-sql.sql:433). completed_at
                    // keeps its historical mapping (LCompDate was the
                    // only date on the line).
                    f.put("lcomp",yes(r,"LComp"));
                    f.put("lcomp_date",r.get("LCompDate"));
                    for (String k : List.of("ActualTime","EstTime"))
                        if (r.get(k) instanceof Number n && n.doubleValue()>=0)
                            f.put(k.equals("ActualTime")?"actual_hours":"estimated_hours",n);
                } else {
                    f.put("description",Objects.toString(r.get("PartDescription"),""));
                    f.put("part_id",ref("parts",r.get("PartID")));
                    f.put("vendor_id",ref("vendors",r.get("VendorID")));
                    f.put("work_order_labor_id",ref("work_order_labor",r.get("WOLaborID")));
                    f.put("quantity",r.get("Quantity"));
                    f.put("unit_price",r.get("Price"));
                    f.put("unit_cost",r.get("Cost"));
                    f.put("taxable",yes(r,"PartTaxable"));
                    f.put("warranty",yes(r,"PWarranty"));
                    f.put("completed_at",r.get("PCompDate"));
                    // 0023: the commission flag/date (legacy
                    // qryEmpComParts PComp=-1; kb/05-query-sql.sql:434)
                    // and the line-level EmployeeID the parts
                    // commission attributes by (tblWOParts.EmployeeID —
                    // no ERRS column before 0023).
                    f.put("pcomp",yes(r,"PComp"));
                    f.put("pcomp_date",r.get("PCompDate"));
                    f.put("employee_id",ref("employees",r.get("EmployeeID")));
                }
            }
            case "customer_alts" -> {
                // 0023: alternate customer contacts (tblCustomersAlt;
                // qryCustomersAltCustomer / ~sq_cfrmCustomerAltSub).
                // Rows without a mapped customer stay in source (the
                // legacy join is an INNER JOIN on CustomerID).
                Long customer = ref("customers",r.get("CustomerID"));
                if (customer==null) return false;
                f.put("customer_id",customer);
                f.put("vehicle_id",ref("assets",r.get("VehicleID")));
            }
            default -> throw new IllegalStateException(table);
        }
        return true;
    }
}
