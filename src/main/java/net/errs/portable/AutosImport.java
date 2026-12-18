package net.errs.portable;

import com.healthmarketscience.jackcess.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import static net.errs.engine.EngineDb.*;
import static net.errs.engine.Money.fitWidth;

/** Historical projections plus the legacy accounting carry-over (GL
 *  journal, AR, AP — see {@link AutosAccountingImport}). Never imports
 *  a login. */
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
                "internal_comments","InternalComments","tax_exemption_reference","ResaleNo"),
        new Mapping("tblVehicles","Vehicle ID","assets","asset_id",
                "manufacturer","Make","model","Model","unit_number","VehicleTagID","vin","Vin","color","Color",
                "engine","Engine","transmission","Trans","license_plate","License","license_region","LicState","drive_axel","DriveAxel","notes","Comments"),
        new Mapping("tblEmployees","EmployeeId","employees","employee_id","phone","OfficePhone"),
        new Mapping("tblVendors","VendorID","vendors","vendor_id",
                "vendor_code","VendorID","contact_name","ContactName","phone","Phone","email","email",
                "address_line1","Address","city","City","region","State","postal_code","Zip","notes","Comments"),
        new Mapping("tblParts","PartID","parts","part_id","sku","SKUNo","notes","Comments","tire_size","TireSize"),
        new Mapping("tblWorkorders","WorkorderID","work_orders","work_order_id",
                "complaint","Problem","recommendations","Recomandation","purchase_order_reference","PurchaseOrderNumber"),
        // Labor types (legacy tblLaborTypes, kb/13: 56 of 59 rows land,
        // 3 blank-Title rows stay in source) BEFORE tblWOLabor so the
        // line-level labor_code_id resolves through the ids map. The
        // legacy 'Desciption' typo column maps fine through row.get.
        // default_hours/taxable/active/track_id are NOT editable: the
        // export sync compares strings, so only the two text columns
        // round-trip (same text-only rule as every mapping above).
        new Mapping("tblLaborTypes","LaborTypeID","labor_codes","labor_code_id",
                "title","Title","description","Desciption"),
        new Mapping("tblWOLabor","LaborID","work_order_labor","work_order_labor_id"),
        new Mapping("tblWOParts","WorkOrderPartID","work_order_parts","work_order_part_id"),
        new Mapping("tblCustomersAlt","AltCustomerID","customer_alts","customer_alt_id",
                "company_name","CompanyName","contact_first_name","ContactFirstName",
                "contact_last_name","ContactLastName","phone_number","PhoneNumber"),
        // Canned jobs (kb/03: tblCanedHeader CanedID/Desc/Name/
        // Make/Model/EarlyYear/LateYear -> canned_jobs). The legacy
        // 'Quick Code' field IS Name (frmCannedListSub labels,
        // corpus:10079); code carries the CanedID verbatim (the
        // labor_codes.code rule). The lines need this header's ids
        // map, so they land in the dedicated cannedLines() block
        // after the loop.
        new Mapping("tblCanedHeader","CanedID","canned_jobs","canned_job_id",
                "description","Desc","name","Name","manufacturer","Make","model","Model"),
        // Employee notes (ReminderService: tblInternalReminders ->
        // internal_reminders, the legacy "reminders" feature's employee
        // note board). emp_id is the legacy free-form employee code
        // text (ReminderService.internalColumns), NOT a resolved
        // employee reference. shop_id/ir_date/ir_time land through the
        // projection: the shop scoping is the importer's, and the two
        // datetime cells do not round-trip through the export sync's
        // string comparison (the text-only editable rule).
        new Mapping("tblInternalReminders","ReminderID","internal_reminders",
                "internal_reminder_id","emp_id","EmpID","notes","IRNotes"),
        // Standard recommendations library (migration 0019: legacy
        // tblStandardRecommendations backs frmStrdRec, a maintained
        // WO-detail surface — 0 rows in the shop MDB but the ERRS
        // counterpart is created empty). RecTitle/RecDetail carry
        // over; a blank title keeps the row in source (the
        // labor_codes Title NOT NULL rule).
        new Mapping("tblStandardRecommendations","RecID",
                "standard_recommendations","standard_recommendation_id",
                "rec_title","RecTitle","rec_detail","RecDetail")
    );

    private final Connection c;
    private final String customerNames;
    private final long shopId;
    private final Map<String,Map<String,Long>> ids = new HashMap<>();
    private final Map<Long,Integer> lines = new HashMap<>();
    /** tblCustomerTypes TypeID -> TypeDesc and tblSourceofCustomer
     *  SourceID -> SourceOfCustomer: lookup maps the customers
     *  projection resolves TypeID/SourceID through (the
     *  backfill_customer_source_type.py rule). Empty when the shop
     *  MDB lacks the table — the projection then keeps the raw code. */
    private Map<String,String> customerTypes = Map.of();
    private Map<String,String> customerSources = Map.of();
    /** Shop A–D price level ids, seeded at import start. */
    private final Map<String, Long> priceLevelIds = new LinkedHashMap<>();
    /** Lazy shop stock locations: code (upper) -> id, plus the
     *  MAIN/first fallback for legacy Location codes ERRS lacks. */
    private Map<String, Long> locations;
    private Long defaultLocation;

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
        // The customer type/source lookup maps (the Python reference
        // exports them as "lookup maps for customer type/source
        // (not imported as tables)"): the customers projection
        // resolves the legacy codes through them.
        customerTypes = lookup(db, "tblCustomerTypes", "TypeID", "TypeDesc");
        customerSources = lookup(db, "tblSourceofCustomer",
                "SourceID", "SourceOfCustomer");
        // The import is the explicit setup moment that carries the
        // legacy RetailPrice A–D data: seed the shop's price levels
        // first so part_prices rows have somewhere to land.
        seedPriceLevels();
        // 0024: the pay-type master lands BEFORE the TABLES loop —
        // the employees case resolves pay_type_id through this
        // mapping (the legacy frmEmployees Pay Type combo reads
        // tblPRPayType.PayDesc, ~sq_cfrmEmployees~sq_ccboPayTypeID).
        payTypes(db);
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
                if (m.target().equals("parts")) partSupply(id,row);
                if (m.target().equals("labor_codes")) laborPrices(id,row);
                if (m.target().equals("work_orders"))
                    exec(c,"INSERT INTO mdb_work_totals VALUES(?,?,?,?,?,?,?,?,?,?)",id,
                            row.get("WOLaborTotal"),row.get("WOPartsTotal"),row.get("WOSubletTotal"),
                            row.get("WOShopTotal"),row.get("WODisc"),row.get("WOSubTotal"),
                            row.get("WOTax"),row.get("WOTax2"),row.get("WOTotal"));
            }
            System.out.printf("%s: %d mapped, %d retained only in source%n",m.source(),map.size(),count-map.size());
        }
        groups(db);
        partAlts(db);
        partKits(db);
        laborTracks(db);
        cannedLines(db);
        estimates(db);
        woSublets(db);
        altVendors(db);
        maintenance(db);
        clockPunches(db);
        banking(db);
        // The accounting carry-over (GL journal, AR, AP) runs on the
        // same transaction and the same mapped legacy ids.
        new AutosAccountingImport(c, db, ids, shopId).run();
        Set<String> dedicated = Set.of("tblPartGroup", "tblPartsAlt",
                "tblPartsKits",
                "tblLaborTrackTypes", "tblCanedParts", "tblCanedLabor",
                "tblPRPayType",
                // The time-clock family (clockPunches: time_entries
                // intervals). tblEmpTransType is NOT listed: the
                // display-only enum lands nowhere, so its honest
                // "retained only in source" line stays (the
                // tblAPDetail precedent — report-only disposition).
                "tblEmpTimeClock", "tblWOLaborEmpTime",
                "tblQEstimate", "tblQEstimateCustomers", "tblQEParts",
                "tblQELabor",
                "tblGLChartofAccounts", "tblGLTransactions",
                "tblTypeofPayment", "tblARPaymentHeader",
                "tblARPaymentDetail", "tblAPHeader", "tblAPDetail",
                "tblAPPayments", "tblWOSublet", "tblPartsAltVendors",
                "tblReminders", "tblRemindersSet",
                // Consumed as the customer type/source lookup maps,
                // not imported as tables (the Python reference rule).
                "tblCustomerTypes", "tblSourceofCustomer",
                // fx-import-banking-cw-family: the banking() block
                // lands the three check-writer masters the banking
                // module READS. The rest of the CW family
                // (tblCWCheckWriter / tblCWFirstTime /
                // tblCWPreferences / tblCashDraw) is the scope-
                // decision set (FX-BANKING-CW.md RECOMMENDATION) —
                // it deliberately stays out of both lists so the
                // census below prints it as retained-in-source.
                "tblCWBankAccounts", "tblCWTypeofAccount",
                "tblCWPayees");
        for (String name : db.getTableNames())
            if (TABLES.stream().noneMatch(m -> m.source().equalsIgnoreCase(name))
                    && dedicated.stream().noneMatch(name::equalsIgnoreCase))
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

    /** fx-wo-complaint-hrs-routing: a bare machine-hour reading typed
     *  into a legacy Problem memo (the shop's HRS habit — carryover MDB
     *  census: 18 shop-363 work orders, variants 'HRS:1552',
     *  'hrs: 4045', 'hrs: 1133', 'HRS:4443.33'). {@code hours} is null
     *  when the memo is not a bare reading (the complaint passes
     *  through unchanged); otherwise it carries the reading and the
     *  complaint remainder — null, because the bare pattern consumes
     *  the whole memo (the proper empty state). */
    record HrsRoute(BigDecimal hours, String complaint) {}

    private static final java.util.regex.Pattern BARE_HRS =
            java.util.regex.Pattern.compile(
                    "^hrs:\\s*([0-9]+(?:\\.[0-9]+)?)$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    static HrsRoute routeHrs(String problem) {
        if (problem==null) return new HrsRoute(null,null);
        var m = BARE_HRS.matcher(problem);
        if (!m.matches()) return new HrsRoute(null,problem);
        return new HrsRoute(new BigDecimal(m.group(1)),null);
    }

    /** A legacy lookup table (key column -> text column) as a map,
     *  trimmed on both sides; an absent table yields an empty map
     *  (the callers fall back to the raw code). */
    private static Map<String,String> lookup(Database db, String table,
            String key, String value) throws IOException {
        Map<String,String> map = new LinkedHashMap<>();
        Table t = db.getTable(table);
        if (t == null) return map;
        for (Row row : t) {
            String k = Objects.toString(row.get(key), "").trim();
            if (!k.isEmpty())
                map.put(k, Objects.toString(row.get(value), "").trim());
        }
        return map;
    }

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
                // TypeID/SourceID resolve through the lookup maps
                // (the backfill_customer_source_type.py rule the
                // CustomerTypeReport/CustomerSourceReport javadocs
                // document): the code lands as its description
                // ('Ret' -> 'Retail'), an unknown code or the
                // legacy zero/blank source stays unset. customer_type
                // is NOT an editable column: the export sync must not
                // write the resolved name back into the legacy code
                // column (the customer_source rule). A shop MDB
                // without the lookup table keeps the raw code.
                String typeId = Objects.toString(r.get("TypeID"), "").trim();
                if (!typeId.isEmpty())
                    f.put("customer_type", customerTypes.isEmpty() ? typeId
                            : customerTypes.get(typeId));
                String sourceId = Objects.toString(r.get("SourceID"), "")
                        .trim();
                if (!sourceId.isEmpty() && !"0".equals(sourceId))
                    f.put("customer_source", customerSources.isEmpty()
                            ? sourceId : customerSources.get(sourceId));
                f.put("tax_exempt",yes(r,"TaxExempt"));
                // Legacy credit limit (tblCustomers.CreditLim)
                // carries over; ck_customers_credit keeps negatives
                // out (they stay in source, field omitted).
                if (r.get("CreditLim") instanceof Number cl
                        && cl.doubleValue() >= 0)
                    f.put("credit_limit",cl);
            }
            case "assets" -> {
                String year = Objects.toString(r.get("Year"), "").trim();
                if (year.matches("[0-9]{4}")) f.put("model_year", Integer.valueOf(year));
                f.put("manufacture_date", r.get("ManufactureDate"));
                // 0025: legacy AirCond is a Boolean; the frmWODetail
                // Vehicle Information panel shows Yes/No (International
                // capture), so the import stores the display form.
                Object airCond = r.get("AirCond");
                if (airCond != null) {
                    f.put("air_cond", Boolean.parseBoolean(
                            airCond.toString()) ? "Yes" : "No");
                }
            }
            case "employees" -> {
                f.put("employee_code",key);
                f.put("first_name",Objects.toString(r.get("Firstname"),""));
                f.put("last_name",Objects.toString(r.get("Lastname"),""));
                f.put("active",yes(r,"Active"));
                // 0024: the frmEmployees detail-form parity fields
                // (employee-detail-form-legacy.png; corpus control
                // names txtMiddlename/txtSupervisor/txtAddr1/
                // txtAddr2/txtCity/txtState/txtZip/txtHomePhone/
                // txtSSN/txtBirthDate/... and the tblEmployees
                // jackcess census). phone stays the editable Office
                // Phone column; Officephone/fax and /data, SearchKey,
                // EEOClass and country are documented source gaps
                // (0024 header). ck_employee_dates keeps an inverted
                // hire/term pair in source instead of tripping the
                // constraint mid-transaction (the canned year rule).
                java.sql.Date hire = dateOrNull(r.get("HireDate"));
                java.sql.Date term = dateOrNull(r.get("TerminationDate"));
                if (hire != null && term != null && term.before(hire))
                    return false;
                f.put("middle_name",r.get("Middlename"));
                f.put("supervisor",r.get("Supervisor"));
                f.put("address_line1",r.get("Addr1"));
                f.put("address_line2",r.get("Addr2"));
                f.put("city",r.get("City"));
                f.put("state",r.get("State"));
                f.put("zip",r.get("Zip"));
                f.put("home_phone",r.get("HomePhone"));
                f.put("ssn",r.get("SSNNo"));
                f.put("birth_date",dateOrNull(r.get("BirthDate")));
                f.put("hire_date",hire);
                f.put("termination_date",term);
                f.put("last_review",dateOrNull(r.get("LastReview")));
                f.put("next_review",dateOrNull(r.get("NextReview")));
                f.put("emerg_notify",r.get("EmergNotify"));
                f.put("current_status",r.get("CurrentStatus"));
                f.put("comments",r.get("Comments"));
                f.put("sex_male",r.get("SexMale"));
                if (r.get("Pay") != null) f.put("pay",r.get("Pay"));
                // The Pay Type combo (tblPRPayType -> pay_types,
                // landed above the loop); an unmapped id stays NULL.
                f.put("pay_type_id",ref("pay_types",r.get("PayTypeID")));
            }
            case "vendors" -> f.put("name",Objects.toString(r.get("CompanyName"),key));
            case "labor_codes" -> {
                // The generic loop never inserts the key column:
                // labor_codes.code carries the legacy LaborTypeID
                // verbatim (the reference importer's txt() rule; both
                // corpora carry no whitespace variant).
                f.put("code",key);
                // Title is NOT NULL in ERRS; a blank Title keeps the
                // row in source (snap20: '67', '72', 'PMI-A' — kb/13).
                if (Objects.toString(r.get("Title"),"").trim().isEmpty())
                    return false;
                // Hours -> default_hours DECIMAL(10,3) HALF_UP, the
                // LaborService.hoursOrNull shape; null stays null.
                if (r.get("Hours") instanceof Number n)
                    f.put("default_hours",fitWidth(
                            new BigDecimal(n.toString()),10,3,"default hours"));
                f.put("taxable",yes(r,"Taxable"));
                // Legacy carries no Active flag; imported codes are
                // active (the reference importer hard-codes TRUE).
                f.put("active",true);
                // LaborTrackID is free text — legacy tolerated empty
                // and unresolved track refs (migration 010), so a
                // dangling id stays as entered; blank stays unset.
                String track = Objects.toString(r.get("LaborTrackID"),"").trim();
                if (!track.isEmpty()) f.put("track_id",track);
            }
            case "parts" -> {
                // Trim the legacy PartID for the search/resolve field:
                // three shop rows carry a leading tab (one also a
                // zero-width mark), and an untrimmed number can never
                // match a trimmed lookup query (EnginePartsTest's
                // historical-imported-row read proved it). The raw key
                // still drives external_record_links and the duplicate
                // map above.
                f.put("part_number",key.trim());
                f.put("description",Objects.toString(r.get("PartDescription"),""));
                f.put("stock_item",yes(r,"Stock"));
                f.put("is_tire",yes(r,"IsTire"));
                f.put("taxable",yes(r,"PartTaxable"));
                f.put("group_id",r.get("GroupID"));
                // Direct carries (kb/13): stocking quantities and
                // charges land on the parts columns they exist for.
                // Vendor link, retail prices and the opening on-hand
                // quantity need the new part id: partSupply.
                if (r.get("MinQuan") instanceof Number n && n.longValue() >= 0)
                    f.put("minimum_quantity",BigDecimal.valueOf(n.longValue()));
                if (r.get("ReorderQuan") instanceof Number n && n.longValue() >= 0)
                    f.put("reorder_quantity",BigDecimal.valueOf(n.longValue()));
                if (r.get("HazWaste") instanceof Number n)
                    f.put("hazardous_charge",n);
                if (r.get("FET") instanceof Number n)
                    f.put("federal_excise_tax",n);
                if (r.get("CoreDep") instanceof Number n)
                    f.put("core_charge",n);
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
                // fx-wo-complaint-hrs-routing: the legacy shop typed
                // machine-hour readings into the Problem memo (WO 18386
                // 'HRS:4443.33'; kb/03 tblWorkorders carries no hours
                // column — only VehicleMilage/VehicleMilageOut). A bare
                // HRS reading routes to engine_hours_in (the check-in
                // reading) and the complaint keeps the remainder; every
                // other memo (including NULL) passes through untouched.
                HrsRoute hrs = routeHrs(Objects.toString(
                        f.get("complaint"), null));
                if (hrs.hours()!=null) {
                    f.put("complaint",hrs.complaint());
                    f.put("engine_hours_in",hrs.hours());
                }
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
                    // kb/13: the line's LaborTypeID resolves through
                    // the labor_codes mapping (tblLaborTypes lands
                    // before tblWOLabor); unmapped/blank-title codes
                    // stay NULL (snap20: 194 lines).
                    f.put("labor_code_id",ref("labor_codes",r.get("LaborTypeID")));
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
            case "canned_jobs" -> {
                // canned_jobs.code carries the legacy CanedID
                // verbatim (the labor_codes.code rule: the grids
                // search code OR name). Name is NOT NULL — the
                // legacy frmCannedJobs add form requires a
                // Description AND a Name (corpus:78097), so a
                // blank name keeps the row in source.
                f.put("code", key);
                if (Objects.toString(r.get("Name"), "").trim().isEmpty())
                    return false;
                // EarlyYear/LateYear: legacy stores 0 for "no
                // year" (snap20: 3 of 9 headers) — zero stays
                // unset (the laborPrices zero-tier rule), and an
                // inverted range would trip ck_canned_job_year
                // mid-transaction, so the row stays in source.
                Integer from = yearOrNull(r.get("EarlyYear"));
                Integer to = yearOrNull(r.get("LateYear"));
                if (from != null && to != null && to < from) return false;
                if (from != null) f.put("year_from", from);
                if (to != null) f.put("year_to", to);
                // Legacy carries no Active flag; imported jobs are
                // active (the labor_codes rule).
                f.put("active", true);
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
            case "internal_reminders" -> {
                // Shop-scoped employee notes (ReminderService: legacy
                // tblInternalReminders -> internal_reminders). The
                // datetime cells land as timestamps (jackcess hands
                // SHORT_DATE_TIME over as LocalDateTime); nulls stay
                // null (the Python import_reminders.py dt() rule).
                f.put("shop_id",shopId);
                f.put("ir_date",timestamp(r.get("IRDate")));
                f.put("ir_time",timestamp(r.get("IRTime")));
            }
            case "standard_recommendations" -> {
                // Migration 0019: rec_title/rec_detail are NOT NULL —
                // a blank title keeps the row in source (the
                // labor_codes Title rule) and a null detail lands as
                // '' (the legacy Memo cell tolerates null; the ERRS
                // column does not).
                f.put("shop_id",shopId);
                if (Objects.toString(r.get("RecTitle"),"").trim().isEmpty())
                    return false;
                if (f.get("rec_detail")==null) f.put("rec_detail","");
            }
            default -> throw new IllegalStateException(table);
        }
        return true;
    }

    /** The shop's A–D price levels, same shape as
     *  PartService.setupPriceLevels (idempotent on code). */
    private void seedPriceLevels() throws SQLException {
        for (String code : List.of("A", "B", "C", "D")) {
            Long existing = querySingle(c,
                    "SELECT price_level_id FROM price_levels"
                    + " WHERE shop_id = ? AND code = ?",
                    rs -> rs.getLong(1), shopId, code);
            priceLevelIds.put(code, existing != null ? existing
                    : insertReturnKey(c, "INSERT INTO price_levels"
                            + " (shop_id, code, description) VALUES (?, ?, ?)",
                            shopId, code, "Price " + code));
        }
    }

    /** Legacy SHORT_DATE_TIME -> java.sql.Date: the DATE columns
      *  carry calendar days and the time part is noise; null stays
      *  null (never read as zero). Jackcess hands back LocalDateTime
      *  for SHORT_DATE_TIME columns. */
    private static java.sql.Date dateOrNull(Object v) {
        if (v instanceof java.time.LocalDateTime dt)
            return java.sql.Date.valueOf(dt.toLocalDate());
        if (v instanceof java.sql.Date d) return d;
        if (v instanceof java.util.Date d)
            return new java.sql.Date(d.getTime());
        return null;
    }

    /** tblPRPayType -> pay_types: the legacy payroll pay-type master
      *  (frmPRPayType maintenance and the frmEmployees Pay Type combo
      *  source, ~sq_cfrmEmployees~sq_ccboPayTypeID:
      *  tblPRPayType.PayDesc ORDER BY PayDesc; snap20: 11 rows).
      *  pay_types (migration 0022) mirrors the table 1:1 but was
      *  never imported — the Pay Type dropdown had no source and
      *  employees.pay_type_id (0024) had nothing to resolve against.
      *  Rows land through insertReturnKey + the ids map; a repeated
      *  PayDesc stays in source (uq_pay_type_desc, the partAlts
      *  seen-set rule), a blank or >20-char PayDesc stays in source
      *  (pay_desc VARCHAR(20) NOT NULL), and an over-wide ShortName
      *  drops just the field (short_name VARCHAR(8); snap20 carries
      *  none over 8). OTPayTypeID/DefaultExpAcct are legacy id
      *  spaces ERRS cannot reuse (0024 header) — source gaps. No
      *  external_record_links entry (the part_groups /
      *  labor_track_types precedent: BankingService owns pay_types
      *  maintenance and its own ids). */
    private void payTypes(Database db) throws SQLException, IOException {
        // The ids map exists even without the source table: the
        // employees case resolves pay_type_id through it on every MDB.
        Map<String, Long> map = new HashMap<>();
        ids.put("pay_types", map);
        Table t = db.getTable("tblPRPayType");
        if (t == null) return;
        int count = 0;
        int mapped = 0;
        Set<String> seen = new HashSet<>();
        for (Row row : t) {
            count++;
            String desc = Objects.toString(row.get("PayDesc"), "").trim();
            if (desc.isEmpty() || desc.length() > 20
                    || !seen.add(desc)) continue;
            String shortName = Objects.toString(row.get("ShortName"), "")
                    .trim();
            long id = insertReturnKey(c, "INSERT INTO pay_types (shop_id,"
                    + " pay_desc, short_name, frequency, hours_per_unit,"
                    + " sys_pay_type, w2_box_code, ot_enabled,"
                    + " ot_quantity, ot_rate) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    shopId, desc,
                    shortName.isEmpty() || shortName.length() > 8
                            ? null : shortName,
                    row.get("Frequency"), row.get("HoursPerUnit"),
                    row.get("SysPayType"), row.get("W2BoxCode"),
                    yes(row, "OTEnabled"), row.get("OTQuantity"),
                    row.get("OTRate"));
            String key = Objects.toString(row.get("PayTypeID"), "");
            if (map.put(key, id) != null)
                throw new IOException("Duplicate key in " + t.getName());
            mapped++;
        }
        System.out.printf("tblPRPayType: %d mapped, %d retained only in source%n",
                mapped, count - mapped);
    }

    /** tblEmpTimeClock + tblWOLaborEmpTime -> time_entries: the legacy
     *  time-clock family. frmEmpClockInOut is the shop clock ("Employee
     *  was Clock In at / Clock OUT at", corpus:78555-78595) writing
     *  tblEmpTimeClock; frmEmpClockInOutWO clocks labor against a WO
     *  line, looking tblWOLaborEmpTime up by WOLaborID+EmployeeID
     *  (corpus:78589). Every legacy row is ONE interval, not an event
     *  pair: all four punch query surfaces compute the duration per
     *  row — IIf(IsNull(Clockout),0,dhMinutes(Clockin,ClockOut))
     *  (corpus:42987/43039; qryEmpPunches lists the raw Clockin/
     *  ClockOut cells, corpus:15277) — never branching on TransTypeID,
     *  so rows land as started_at/ended_at pairs: the time-only cells
     *  (Jet epoch day) on the row's TransDate day (punchMoment), an
     *  open punch (null ClockOut/StopTime) keeping ended_at NULL (the
     *  legacy IsNull shape; the app's own punch() session rows carry
     *  entry_kind 'shift' — the same session semantics).
     *
     *  Employee resolution is the importer's exact employee-code map
     *  (ref "employees"): every legacy punch query INNER JOINs
     *  tblEmployees ON EmployeeID = EmployeeId, so legacy hid the
     *  unmatched free-text codes (research census: SHANE/TONY/GMG/… —
     *  the dev-DB probe found no exact match either) exactly as the
     *  rows stay in source here (time_entries.employee_id NOT NULL).
     *  tblWOLaborEmpTime rows whose WOLaborID resolves to an imported
     *  line land 'labor' with the work_order_labor_id and the line's
     *  work_order_id (EmpPunchesReport/WorkForDayReport read through
     *  them); zero (research: the 125 standalone shop punches) and
     *  dangling ids (58 deleted-line rows) land 'shift' unlinked —
     *  the dangling-ref-tolerated rule.
     *
     *  Source gaps: ClkHrs stays out (ERRS derives minutes from the
     *  interval; the column disagrees with its own row's interval on
     *  75 of 577 checked research rows — it backs the clock form's
     *  footer total, corpus:33420, not an importable measure);
     *  tblEmpTransType (Clock In/Out/Lunch/Break) is display-only in
     *  legacy (the reports join it for the TransType text,
     *  corpus:82502) and entry_kind covers the semantics — no ERRS
     *  table (report-only recommendation in FX-TIMECLOCK.md). Rows
     *  whose ClockOut/StopTime precedes Clockin/StartTime (research:
     *  2 + 3 rows) stay in source rather than trip ck_time_entry_order
     *  mid-transaction; a null TransDate or StartTime stays in source
     *  (started_at NOT NULL — research: LineNo 166, the 58
     *  null-start and the 9 all-null junk rows). F10-safe
     *  structurally: time_entries carries no non-PK unique key (the
     *  FX-IMPORT-DEDUP sweep), so nothing can reject a repeated
     *  interval mid-transaction — exact-duplicate intervals land
     *  both (the test pins it; the research duplicate groups,
     *  LineNo 2/5 shape, are SHANE rows retained by the employee
     *  rule, not by dedup), as legacy's non-DISTINCT queries showed
     *  both. No
     *  external_record_links entries (the labor_track_types/
     *  part_groups precedent: sync() only walks the TABLES mappings,
     *  so a punch link would have no consumer). */
    private void clockPunches(Database db) throws SQLException, IOException {
        // The imported WO labor lines' work orders, for the 'labor'
        // link (work_order_labor.work_order_id is NOT NULL by the
        // generic loop's own WO-resolution rule).
        Map<Long, Long> laborWorkOrders = new HashMap<>();
        for (Object[] r : queryList(c,
                "SELECT work_order_labor_id, work_order_id"
                + " FROM work_order_labor",
                rs -> new Object[] {rs.getLong(1), rs.getLong(2)}))
            laborWorkOrders.put((Long) r[0], (Long) r[1]);
        Table clock = db.getTable("tblEmpTimeClock");
        if (clock != null) {
            int count = 0;
            int mapped = 0;
            for (Row row : clock) {
                count++;
                Long emp = ref("employees", row.get("EmployeeID"));
                if (emp == null) continue;
                Object day = row.get("TransDate");
                LocalDateTime started = punchMoment(day, row.get("Clockin"));
                if (started == null) continue;
                LocalDateTime ended = punchMoment(day, row.get("ClockOut"));
                if (ended != null && ended.isBefore(started)) continue;
                exec(c, "INSERT INTO time_entries (employee_id, entry_kind,"
                        + " started_at, ended_at) VALUES (?, 'shift', ?, ?)",
                        emp, timestamp(started), timestamp(ended));
                mapped++;
            }
            System.out.printf("tblEmpTimeClock: %d mapped, %d retained"
                    + " only in source%n", mapped, count - mapped);
        }
        Table wo = db.getTable("tblWOLaborEmpTime");
        if (wo != null) {
            int count = 0;
            int mapped = 0;
            for (Row row : wo) {
                count++;
                Long emp = ref("employees", row.get("EmployeeID"));
                if (emp == null) continue;
                Object day = row.get("TransDate");
                LocalDateTime started = punchMoment(day, row.get("StartTime"));
                if (started == null) continue;
                LocalDateTime ended = punchMoment(day, row.get("StopTime"));
                if (ended != null && ended.isBefore(started)) continue;
                // WOLaborID 0 is the standalone shop punch; a dangling
                // id (the line was deleted) stays unlinked like every
                // other dangling reference.
                Long line = row.get("WOLaborID") instanceof Number n
                        && n.longValue() > 0
                        ? ref("work_order_labor", row.get("WOLaborID"))
                        : null;
                exec(c, "INSERT INTO time_entries (employee_id,"
                        + " work_order_id, work_order_labor_id, entry_kind,"
                        + " started_at, ended_at, notes)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                        emp,
                        line == null ? null : laborWorkOrders.get(line),
                        line, line == null ? "shift" : "labor",
                        timestamp(started), timestamp(ended),
                        row.get("Notes"));
                mapped++;
            }
            System.out.printf("tblWOLaborEmpTime: %d mapped, %d retained"
                    + " only in source%n", mapped, count - mapped);
        }
    }

    /** The Jet epoch day: the punch tables' time-only DateTime cells
     *  (Clockin/ClockOut/StartTime/StopTime) carry their time on
     *  1899-12-30 — OLE date zero — while the row's TransDate (always
     *  00:00) carries the real calendar day (both corpora's census:
     *  every cell's date part is the epoch). */
    private static final java.time.LocalDate JET_EPOCH =
            java.time.LocalDate.of(1899, 12, 30);

    /** A punch cell as its real moment: a time-only cell (the epoch
     *  day) lands on the row's TransDate day; a cell that already
     *  carries a real day wins verbatim (defensive — both corpora are
     *  all-epoch). Null/unreadable cell -> null (an open punch); an
     *  epoch cell without a TransDate -> null (the day is
     *  unrecoverable — the caller keeps the row in source). */
    private static LocalDateTime punchMoment(Object day, Object cell) {
        LocalDateTime t = cell instanceof LocalDateTime dt ? dt
                : cell instanceof java.util.Date d
                        ? new java.sql.Timestamp(d.getTime()).toLocalDateTime()
                        : null;
        if (t == null || !t.toLocalDate().equals(JET_EPOCH)) return t;
        java.sql.Date d = dateOrNull(day);
        return d == null ? null
                : LocalDateTime.of(d.toLocalDate(), t.toLocalTime());
    }

    /** Vendor link, retail prices and the opening on-hand quantity
     *  for one imported part. Legacy tblParts carries ONE vendor
     *  (VedorID) and cost (UnitPrice); ERRS carries them in
     *  vendor_parts, the RetailPrice A–D columns against the shop's
     *  price levels in part_prices, and OnHand as an opening
     *  inventory movement (the derived on-hand is a movement sum). */
    private void partSupply(long partId, Row r) throws SQLException {
        Long vendor = ref("vendors", r.get("VedorID"));
        if (vendor != null) {
            exec(c, "INSERT INTO vendor_parts (vendor_id, part_id, last_unit_cost)"
                    + " VALUES (?, ?, ?)", vendor, partId, r.get("UnitPrice"));
        }
        String[][] retail = {{"RetailPrice", "A"}, {"RetailPriceB", "B"},
                {"RetailPriceC", "C"}, {"RetailPriceD", "D"}};
        for (String[] pair : retail) {
            if (r.get(pair[0]) != null) {
                exec(c, "INSERT INTO part_prices (part_id, price_level_id, unit_price)"
                        + " VALUES (?, ?, ?)", partId, priceLevelIds.get(pair[1]),
                        r.get(pair[0]));
            }
        }
        if (r.get("OnHand") instanceof Number onHand
                && onHand.doubleValue() != 0) {
            Long location = locationFor(Objects.toString(r.get("Location"), ""));
            if (location != null) {
                exec(c, "INSERT INTO inventory_movements (part_id,"
                        + " stock_location_id, quantity_change, movement_kind,"
                        + " unit_cost, reference, notes)"
                        + " VALUES (?, ?, ?, 'adjustment', ?, 'mdb-import',"
                        + " 'opening balance from Autos2000 tblParts.OnHand')",
                        partId, location,
                        BigDecimal.valueOf(onHand.doubleValue()),
                        r.get("UnitPrice"));
            }
        }
    }

    /** Shop stock locations by code (upper). The legacy Location
     *  codes mostly predate ERRS (fitting shelves, INT, …) and the
     *  shop usually has a single MAIN location, so an unmatched
     *  code falls back to the shop's MAIN (or first) location
     *  rather than dropping the quantity. */
    private Long locationFor(String code) throws SQLException {
        if (locations == null) {
            locations = new LinkedHashMap<>();
            for (Object[] row : queryList(c,
                    "SELECT stock_location_id, code FROM stock_locations"
                    + " WHERE shop_id = ? ORDER BY stock_location_id",
                    rs -> new Object[] {rs.getLong(1), rs.getString(2)}, shopId)) {
                locations.put(((String) row[1]).trim().toUpperCase(Locale.ROOT),
                        (Long) row[0]);
            }
            defaultLocation = locations.isEmpty() ? null
                    : locations.getOrDefault("MAIN",
                            locations.values().iterator().next());
        }
        Long hit = locations.get(code.trim().toUpperCase(Locale.ROOT));
        return hit != null ? hit : defaultLocation;
    }

    /** tblPartGroup -> part_groups: the legacy group master (the
     *  schema's typo'd 'Upadate' column per kb/03). part_groups has
     *  a composite PK, so rows land through exec() — no generated
     *  key and no external_record_links entry. NOT NULL numeric
     *  columns coalesce nulls to 0. */
    private void groups(Database db) throws SQLException, IOException {
        Table t = db.getTable("tblPartGroup");
        if (t == null) return;
        int count = 0;
        int mapped = 0;
        for (Row row : t) {
            count++;
            String gid = Objects.toString(row.get("GroupID"), "").trim();
            if (gid.isEmpty()) continue;
            exec(c, "INSERT INTO part_groups (group_id, shop_id, description,"
                    + " update_flag, use_markup, min1, max1, percent1, min2,"
                    + " max2, percent2, min3, max3, percent3, min4, max4,"
                    + " percent4, b_price, c_price, d_price)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    gid, shopId,
                    Objects.toString(row.get("Description"), ""),
                    yes(row, "Upadate"), yes(row, "UseMarkup"),
                    zero(row.get("Min1")), zero(row.get("Max1")),
                    zero(row.get("Percent1")), zero(row.get("Min2")),
                    zero(row.get("Max2")), zero(row.get("Percent2")),
                    zero(row.get("Min3")), zero(row.get("Max3")),
                    zero(row.get("Percent3")), zero(row.get("Min4")),
                    zero(row.get("Max4")), zero(row.get("Percent4")),
                    zero(row.get("BPrice")), zero(row.get("CPrice")),
                    zero(row.get("DPrice")));
            mapped++;
        }
        System.out.printf("tblPartGroup: %d mapped, %d retained only in source%n",
                mapped, count - mapped);
    }

    /** tblPartsAlt -> part_aliases: the symmetric cross-reference
     *  (kb/06). AltNumber lands as kind 'alternate' (the catalog
     *  list search and the legacy Part Search alternate-number
     *  field), SKUNumber as kind 'sku' (the Alternate SKU field)
     *  when present and distinct. Rows without a mapped part stay
     *  in source. */
    private void partAlts(Database db) throws SQLException, IOException {
        Table t = db.getTable("tblPartsAlt");
        if (t == null) return;
        int count = 0;
        int mapped = 0;
        // Legacy tblPartsAlt can repeat the same value for one part
        // (two rows with the same AltNumber, or one row's AltNumber
        // equalling another row's SKUNumber); uq_part_alias
        // (part_id, alternate_number) would reject the second insert
        // mid-transaction. Track emitted keys and skip repeats.
        Set<String> seen = new HashSet<>();
        for (Row row : t) {
            count++;
            Long part = ref("parts", row.get("PartID"));
            String alt = Objects.toString(row.get("AltNumber"), "").trim();
            String sku = Objects.toString(row.get("SKUNumber"), "").trim();
            if (part == null) continue;
            boolean any = false;
            if (!alt.isEmpty() && seen.add(part + "\u0000" + alt)) {
                exec(c, "INSERT INTO part_aliases (part_id, alternate_number,"
                        + " alias_kind) VALUES (?, ?, 'alternate')", part, alt);
                any = true;
            }
            if (!sku.isEmpty() && !sku.equals(alt)
                    && seen.add(part + "\u0000" + sku)) {
                exec(c, "INSERT INTO part_aliases (part_id, alternate_number,"
                        + " alias_kind) VALUES (?, ?, 'sku')", part, sku);
                any = true;
            }
            if (any) mapped++;
        }
        System.out.printf("tblPartsAlt: %d mapped, %d retained only in source%n",
                mapped, count - mapped);
    }

    /** tblPartsKits -> part_kit_components: the legacy kit associations
      *  (the frmParts "Associated Items" subform / frmPartsKits: the
      *  record source is the table verbatim — SELECT ID, PartNumber,
      *  KitPartNumber, Quantity, UsePart FROM tblPartsKits,
      *  kb/05-query-sql.sql:477; PartNumber is the kit part,
      *  KitPartNumber the component — the legacy join
      *  tblParts.PartID = tblPartsKits.KitPartNumber and the
      *  frmPartsKits component combo reads tblParts.PartID,
      *  corpus:83956/24904 — both sides free text against
      *  tblParts.PartID). part_kit_components carries a composite PK,
      *  so the generic TABLES loop would throw "insert produced no
      *  key": rows land through exec() (the part_groups precedent)
      *  with an F10 seen-set on the resolved id pair — a repeated pair
      *  would violate the PK mid-transaction (the live census carries
      *  the FLUID/+1400/2000 repeat, quantities 2 then 1; keep-first
      *  lands the 2, never a fabricated sum — the FX-PARTS-KITS.md
      *  RECOMMENDATION puts the sum question to Jesse). Quantity=0/null
      *  violates ck_part_kit_qty (the tblWOParts/estimate-line
      *  zero-skip rule — checked BEFORE the seen-set so a zero first
      *  occurrence does not block a valid repeat), a self-reference
      *  violates ck_part_kit_no_self, and an unresolvable side stays
      *  in source (the clockPunches employee-resolution rule — the
      *  live census's seven rows are ALL unresolvable: FLUID/+1200/99
      *  and their components match no tblParts.PartID, so all seven
      *  stay "retained only in source" on the research MDB). UsePart
      *  is dropped: its only legacy consumer is the WO-expansion
      *  filter (frmWODetail's UsePart=-1 kit expansion;
      *  qryPartsKitsUncheck lists the unchecked ones), a surface ERRS
      *  does not have — the part-detail Kit Components list
      *  (PartService.partDetail) is the reference view, the parity of
      *  the unfiltered Associated Items subform (FX-PARTS-KITS.md
      *  HANDOFF carries the column proposal). No
      *  external_record_links entries (the part_groups/part_aliases
      *  precedent: sync() only walks the TABLES mappings). */
    private void partKits(Database db) throws SQLException, IOException {
        Table t = db.getTable("tblPartsKits");
        if (t == null) return;
        int count = 0;
        int mapped = 0;
        Set<String> seen = new HashSet<>();
        for (Row row : t) {
            count++;
            String kit = Objects.toString(row.get("PartNumber"), "")
                    .trim();
            String comp = Objects.toString(row.get("KitPartNumber"), "")
                    .trim();
            if (kit.isEmpty() || comp.isEmpty()) continue;
            Long kitId = ref("parts", kit);
            Long compId = ref("parts", comp);
            if (kitId == null || compId == null || kitId.equals(compId))
                continue;
            if (!(row.get("Quantity") instanceof Number q)
                    || q.doubleValue() <= 0) continue;
            if (!seen.add(kitId + "\u0000" + compId)) continue;
            exec(c, "INSERT INTO part_kit_components (kit_part_id,"
                    + " component_part_id, quantity) VALUES (?, ?, ?)",
                    kitId, compId, q);
            mapped++;
        }
        System.out.printf("tblPartsKits: %d mapped, %d retained only"
                + " in source%n", mapped, count - mapped);
    }

    /** tblLaborTrackTypes -> labor_track_types: the legacy track
     *  master (migration 010; snap20: 56 rows). Composite PK
     *  (shop_id, track_id) — insertReturnKey cannot take it, so rows
     *  land through exec() with a seen-set guard (F10): a repeated
     *  LaborTrackID would violate the PK mid-transaction. The key is
     *  case-folded because track_id is utf8mb4_unicode_ci (neither
     *  corpus carries a repeat today; the fixture pins the guard).
     *  account/labor_rate coalesce nulls to the NOT NULL defaults
     *  (''/0) — the app's own add form leaves them at those defaults.
     *  No external_record_links entry (the Python reference importer
     *  links only labor codes; part_groups/part_aliases precedent). */
    private void laborTracks(Database db) throws SQLException, IOException {
        Table t = db.getTable("tblLaborTrackTypes");
        if (t == null) return;
        int count = 0;
        int mapped = 0;
        Set<String> seen = new HashSet<>();
        for (Row row : t) {
            count++;
            String tid = Objects.toString(row.get("LaborTrackID"),"").trim();
            if (tid.isEmpty() || !seen.add(tid.toLowerCase(Locale.ROOT)))
                continue;
            exec(c, "INSERT INTO labor_track_types (track_id, shop_id,"
                    + " description, account, labor_rate) VALUES (?,?,?,?,?)",
                    tid, shopId,
                    Objects.toString(row.get("LaborDesc"),"").trim(),
                    Objects.toString(row.get("Account"),"").trim(),
                    zero(row.get("LaborRate")));
            mapped++;
        }
        System.out.printf("tblLaborTrackTypes: %d mapped, %d retained only in source%n",
                mapped, count - mapped);
    }

    /** tblCanedParts + tblCanedLabor -> canned_job_lines: the
     *  legacy line-kind split (kb/03; the frmCannedJobs subforms
     *  frmCanedParts/frmCanedLabor, corpus:1686-1689). Part lines
     *  carry Quantity/Price/PartDescription; labor lines carry
     *  EstTime (the hours CannedJobsService.copyToWorkOrder feeds
     *  to addLabor)/LaborRate/Description. The legacy LineNo is a
     *  single global sequence shared by BOTH tables (snap20: parts
     *  42–69 and labor 58–77 interleave; zero (CanedID, LineNo)
     *  collisions), so it carries over verbatim and
     *  uq_canned_job_line holds. F10: a seen-set on job+NUL+LineNo
     *  skips exact repeats — the guard also covers a per-job
     *  LineNo convention where the two tables could collide on one
     *  line number (the tblPartsAlt uq_part_alias precedent).
     *  Rows without a mapped header stay in source; ck_canned_job_
     *  line_qty (quantity > 0) keeps zero/negative/null-quantity
     *  lines out (the tblWOParts zero-skip rule). part_id/
     *  labor_code_id resolve through the parts/labor_codes maps;
     *  a dangling ref stays NULL as legacy tolerated. No
     *  external_record_links entries (the part_groups/
     *  part_aliases/labor_track_types precedent). */
    private void cannedLines(Database db) throws SQLException, IOException {
        Set<String> seen = new HashSet<>();
        int count = 0;
        int mapped = 0;
        Table parts = db.getTable("tblCanedParts");
        if (parts != null) {
            for (Row row : parts) {
                count++;
                Long job = ref("canned_jobs", row.get("CanedID"));
                if (job == null) continue;
                if (!(row.get("LineNo") instanceof Number ln)) continue;
                if (!(row.get("Quantity") instanceof Number q)
                        || q.doubleValue() <= 0) continue;
                if (!seen.add(job + "\u0000" + ln)) continue;
                exec(c, "INSERT INTO canned_job_lines (canned_job_id,"
                        + " line_number, line_kind, part_id, description,"
                        + " quantity, unit_price_override)"
                        + " VALUES (?, ?, 'part', ?, ?, ?, ?)",
                        job, ln, ref("parts", row.get("PartID")),
                        Objects.toString(row.get("PartDescription"), ""),
                        q, row.get("Price"));
                mapped++;
            }
        }
        Table labor = db.getTable("tblCanedLabor");
        if (labor != null) {
            for (Row row : labor) {
                count++;
                Long job = ref("canned_jobs", row.get("CanedID"));
                if (job == null) continue;
                if (!(row.get("LineNo") instanceof Number ln)) continue;
                if (!(row.get("EstTime") instanceof Number q)
                        || q.doubleValue() <= 0) continue;
                if (!seen.add(job + "\u0000" + ln)) continue;
                exec(c, "INSERT INTO canned_job_lines (canned_job_id,"
                        + " line_number, line_kind, labor_code_id,"
                        + " description, quantity, unit_price_override)"
                        + " VALUES (?, ?, 'labor', ?, ?, ?, ?)",
                        job, ln,
                        ref("labor_codes", row.get("LaborTypeID")),
                        Objects.toString(row.get("Description"), ""),
                        q, row.get("LaborRate"));
                mapped++;
            }
        }
        System.out.printf("tblCanedParts/tblCanedLabor: %d mapped,"
                + " %d retained only in source%n", mapped, count - mapped);
    }

    /** tblQEstimate + tblQEstimateCustomers + tblQEParts/tblQELabor ->
     *  estimates / estimate_lines: the Quick-Estimate family (the
     *  frmQEDetail screen, qryQEOpenTickets' Open Estimates tab). The
     *  header carries NO status column (kb/03), so imported estimates
     *  land 'draft' — the schema default and the status the All Open
     *  Tickets grid shows. tblQEstimateCustomers is the legacy form's
     *  customer/vehicle snapshot keyed by the header's ECustomerID;
     *  its SCustomerID/SVehicleID are the form's own pointers into the
     *  mapped masters, and an estimate whose customer does not resolve
     *  (the walk-in shape — the snapshot is the only copy) stays in
     *  source. F10: a case-folded seen-set on EstimateID skips repeats
     *  — estimate_number is utf8mb4_unicode_ci and uq_estimate_number
     *  would trip mid-transaction (the laborTracks rule). DateReceived
     *  carries to created_at (NOT NULL, CURRENT_TIMESTAMP(6) default);
     *  DateRequired stays out — a required-by date is not a validity
     *  date. Legacy carries no line numbers: parts land first, then
     *  labor, numbered per estimate (uq_est_line_number). ck_est_line_
     *  qty (quantity > 0) keeps zero/null-quantity and zero-EstTime
     *  lines out (the tblWOParts zero-skip rule, checked before the
     *  line counter so skips leave no gap) and unit_price is NOT NULL,
     *  so a null Price/LaborRate stays in source too. 'Est' free-text
     *  PartID/LaborTypeID resolve to NULL FKs as legacy tolerated.
     *  The header carries an external_record_links entry (the generic-
     *  loop convention); lines carry none (the canned-lines precedent). */
    private void estimates(Database db) throws SQLException, IOException {
        // The snapshot's own pointers into the mapped master tables.
        Map<Long, Long> customers = new HashMap<>();
        Map<Long, Long> vehicles = new HashMap<>();
        Table snap = db.getTable("tblQEstimateCustomers");
        if (snap != null)
            for (Row row : snap)
                if (row.get("ECustomerID") instanceof Number n) {
                    customers.put(n.longValue(),
                            row.get("SCustomerID") instanceof Number s
                                    ? s.longValue() : null);
                    vehicles.put(n.longValue(),
                            row.get("SVehicleID") instanceof Number v
                                    ? v.longValue() : null);
                }
        int count = 0;
        int mapped = 0;
        Map<String, Long> estIds = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        Table header = db.getTable("tblQEstimate");
        if (header != null)
            for (Row row : header) {
                count++;
                String eid = Objects.toString(row.get("EstimateID"), "")
                        .trim();
                if (eid.isEmpty()) continue;
                String fold = eid.toLowerCase(Locale.ROOT);
                if (!seen.add(fold)) continue;
                Long ekey = row.get("ECustomerID") instanceof Number n
                        ? n.longValue() : null;
                Long customer = ekey == null ? null
                        : ref("customers", customers.get(ekey));
                if (customer == null) continue;
                Long asset = ekey == null ? null
                        : ref("assets", vehicles.get(ekey));
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("estimate_number", eid);
                f.put("shop_id", shopId);
                f.put("customer_id", customer);
                if (asset != null) f.put("asset_id", asset);
                f.put("status", "draft");
                if (row.get("Problem") != null)
                    f.put("problem", row.get("Problem"));
                // created_at is NOT NULL with a CURRENT_TIMESTAMP(6)
                // default: DateReceived carries when present, the
                // default covers the rest.
                if (row.get("DateReceived") instanceof LocalDateTime received)
                    f.put("created_at", received);
                String sql = "INSERT INTO estimates("
                        + String.join(",", f.keySet()) + ") VALUES ("
                        + String.join(",",
                                Collections.nCopies(f.size(), "?")) + ")";
                long id = insertReturnKey(c, sql, f.values().toArray());
                estIds.put(fold, id);
                mapped++;
                exec(c, "INSERT INTO external_record_links"
                        + "(external_system_id,entity_type,local_id,"
                        + "external_table,external_id) VALUES(1,?,?,?,?)",
                        "estimate", id, "tblQEstimate", eid);
            }
        System.out.printf("tblQEstimate: %d mapped,"
                + " %d retained only in source%n", mapped, count - mapped);
        // Lines: per-estimate numbering, parts first then labor.
        Map<String, Integer> lineNo = new HashMap<>();
        int lineCount = 0;
        int lineMapped = 0;
        Table parts = db.getTable("tblQEParts");
        if (parts != null)
            for (Row row : parts) {
                lineCount++;
                String fold = Objects.toString(row.get("EstimateID"), "")
                        .trim().toLowerCase(Locale.ROOT);
                Long est = estIds.get(fold);
                if (est == null) continue;
                if (!(row.get("Quantity") instanceof Number q)
                        || q.doubleValue() <= 0) continue;
                if (!(row.get("Price") instanceof Number p)) continue;
                exec(c, "INSERT INTO estimate_lines (estimate_id,"
                        + " line_number, line_kind, part_id, description,"
                        + " quantity, unit_price, taxable)"
                        + " VALUES (?, ?, 'part', ?, ?, ?, ?, ?)",
                        est, lineNo.merge(fold, 1, Integer::sum),
                        ref("parts", row.get("PartID")),
                        Objects.toString(row.get("PartDescription"), ""),
                        q, p, yes(row, "PartTaxable"));
                lineMapped++;
            }
        Table labor = db.getTable("tblQELabor");
        if (labor != null)
            for (Row row : labor) {
                lineCount++;
                String fold = Objects.toString(row.get("EstimateID"), "")
                        .trim().toLowerCase(Locale.ROOT);
                Long est = estIds.get(fold);
                if (est == null) continue;
                if (!(row.get("EstTime") instanceof Number q)
                        || q.doubleValue() <= 0) continue;
                if (!(row.get("LaborRate") instanceof Number p)) continue;
                exec(c, "INSERT INTO estimate_lines (estimate_id,"
                        + " line_number, line_kind, labor_code_id,"
                        + " description, quantity, unit_price, taxable)"
                        + " VALUES (?, ?, 'labor', ?, ?, ?, ?, ?)",
                        est, lineNo.merge(fold, 1, Integer::sum),
                        ref("labor_codes", row.get("LaborTypeID")),
                        Objects.toString(row.get("Description"), ""),
                        q, p, yes(row, "LaborTaxable"));
                lineMapped++;
            }
        System.out.printf("tblQEParts/tblQELabor: %d mapped,"
                + " %d retained only in source%n", lineMapped,
                lineCount - lineMapped);
    }

    /** tblWOSublet -> work_order_sublets: the legacy sublet lines
     *  (kb/03: LineNo/WorkOrderID/SubletCompany/SubletDesc/
     *  SubletCost/SubletSell/Taxable — the WO detail's sublet band,
     *  WorkOrderViewService). SubletCompany is free text: it
     *  resolves to a vendor only on a trimmed exact CompanyName
     *  match, first vendor wins (the Python reference importer's
     *  setdefault rule); a mismatch stays NULL as legacy tolerated.
     *  The description falls back to the company name
     *  (SubletDesc or SubletCompany or ''), LineNo carries over
     *  verbatim and uq_wo_sublet_line holds — F10: a seen-set on
     *  wo+NUL+LineNo skips exact repeats; a row without a numeric
     *  LineNo stays in source (the canned-line rule). Rows on a
     *  work order that did not import (orphan WorkOrderID) stay in
     *  source. Null costs coalesce to 0 (the reference's money4
     *  default; sale_price is NOT NULL). No external_record_links
     *  entries (the part_groups/part_aliases/labor_track_types/
     *  canned_job_lines precedent). */
    private void woSublets(Database db) throws SQLException, IOException {
        Table t = db.getTable("tblWOSublet");
        if (t == null) return;
        Map<String,Long> vendorNames = new LinkedHashMap<>();
        Table vendors = db.getTable("tblVendors");
        if (vendors != null) {
            for (Row row : vendors) {
                String nm = Objects.toString(row.get("CompanyName"), "")
                        .trim();
                Long vid = ref("vendors", row.get("VendorID"));
                if (!nm.isEmpty() && vid != null)
                    vendorNames.putIfAbsent(nm, vid);
            }
        }
        int count = 0;
        int mapped = 0;
        Set<String> seen = new HashSet<>();
        for (Row row : t) {
            count++;
            Long wo = ref("work_orders", row.get("WorkOrderID"));
            if (wo == null) continue;
            if (!(row.get("LineNo") instanceof Number ln)) continue;
            if (!seen.add(wo + "\u0000" + ln)) continue;
            String comp = Objects.toString(row.get("SubletCompany"), "")
                    .trim();
            String desc = Objects.toString(row.get("SubletDesc"), "");
            exec(c, "INSERT INTO work_order_sublets (work_order_id,"
                    + " vendor_id, line_number, description, cost,"
                    + " sale_price, taxable) VALUES (?,?,?,?,?,?,?)",
                    wo, comp.isEmpty() ? null : vendorNames.get(comp),
                    ln, desc.isBlank() ? comp : desc,
                    zero(row.get("SubletCost")), zero(row.get("SubletSell")),
                    yes(row, "Taxable"));
            mapped++;
        }
        System.out.printf("tblWOSublet: %d mapped, %d retained only in source%n",
                mapped, count - mapped);
    }

    /** tblPartsAltVendors -> vendor_parts: the alternate-vendor
     *  cost history (the Python reference importer's vendor_parts
     *  lane). PartNumber/VendorID resolve through the parts/vendors
     *  maps; an orphan on either side (or a blank VendorID) stays
     *  in source — vendor_parts.vendor_id/part_id are NOT NULL. The
     *  legacy PartNumber lands as vendor_part_number; duplicate
     *  (vendor, part, part number) price-history rows collapse to
     *  the highest LineNo — F10: last cost wins (the reference's
     *  uq_vendor_part rule; the schema carries the key as a plain
     *  index, so the collapse keeps one row per pair by
     *  construction). Null costs coalesce to 0 (the reference's
     *  money4 default). No external_record_links entries (the
     *  part_groups/part_aliases precedent). */
    private void altVendors(Database db) throws SQLException, IOException {
        Table t = db.getTable("tblPartsAltVendors");
        if (t == null) return;
        Map<String,Object[]> byKey = new LinkedHashMap<>();
        int count = 0;
        for (Row row : t) {
            count++;
            String pid = Objects.toString(row.get("PartNumber"), "").trim();
            String vid = Objects.toString(row.get("VendorID"), "").trim();
            Long part = pid.isEmpty() ? null : ref("parts", pid);
            Long vendor = vid.isEmpty() ? null : ref("vendors", vid);
            if (part == null || vendor == null) continue;
            long ln = row.get("LineNo") instanceof Number n
                    ? n.longValue() : 0;
            String key = vendor + "\u0000" + part + "\u0000" + pid;
            Object[] prev = byKey.get(key);
            if (prev == null || ln >= (Long) prev[0])
                byKey.put(key, new Object[] {ln, vendor, part, pid,
                        zero(row.get("Cost"))});
        }
        int mapped = 0;
        for (Object[] v : byKey.values()) {
            exec(c, "INSERT INTO vendor_parts (vendor_id, part_id,"
                    + " vendor_part_number, last_unit_cost)"
                    + " VALUES (?, ?, ?, ?)", v[1], v[2], v[3], v[4]);
            mapped++;
        }
        System.out.printf("tblPartsAltVendors: %d mapped, %d retained"
                + " only in source%n", mapped, count - mapped);
    }

    /** tblReminders + tblRemindersSet -> maintenance_plans +
     *  maintenance_reminders: the legacy maintenance family (the
     *  Python reference importer's maintenance lane; ReminderService
     *  and VehicleServiceDueReport read the ERRS tables). Plans:
     *  ReminderName is NOT NULL — a blank name stays in source; the
     *  legacy DefaultDays/DefaultMiles 0/empty are no interval, so
     *  a plan without a positive interval stays in source
     *  (ck_maintenance_has_interval). Reminders: an orphan/unimported
     *  ReminderID or an orphan VehicleID stays in source (asset_id
     *  is NOT NULL); a CustomerID derefs to NULL as legacy
     *  tolerated; DateFinished/DateDue carry their DATE part, a
     *  negative/null Mileage stays unset, DateSent lands as the
     *  notification timestamp and the legacy Sent flag derives the
     *  status done/active (ck_reminder_status). F10: neither target
     *  carries a unique key — one insert per legacy row by
     *  construction. No external_record_links entries (the
     *  part_groups/part_aliases precedent). */
    private void maintenance(Database db) throws SQLException, IOException {
        Map<String,Long> planIds = new LinkedHashMap<>();
        int count = 0;
        int mapped = 0;
        Table plans = db.getTable("tblReminders");
        if (plans != null) {
            for (Row row : plans) {
                count++;
                String rid = Objects.toString(row.get("ReminderID"), "")
                        .trim();
                String name = Objects.toString(row.get("ReminderName"), "")
                        .trim();
                if (name.isEmpty()) continue;
                Integer days = positiveInt(row.get("DefaultDays"));
                Integer miles = positiveInt(row.get("DefaultMiles"));
                if (days == null && miles == null) continue;
                Long id = insertReturnKey(c,
                        "INSERT INTO maintenance_plans (name,"
                        + " interval_days, interval_miles, active)"
                        + " VALUES (?,?,?,TRUE)", name, days, miles);
                if (!rid.isEmpty()) planIds.put(rid, id);
                mapped++;
            }
        }
        Table rems = db.getTable("tblRemindersSet");
        int rcount = 0;
        int rmapped = 0;
        if (rems != null) {
            for (Row row : rems) {
                rcount++;
                Long plan = planIds.get(Objects.toString(
                        row.get("ReminderID"), "").trim());
                if (plan == null) continue;
                Long asset = ref("assets", row.get("VehicleID"));
                if (asset == null) continue;
                String cid = Objects.toString(row.get("CustomerID"), "")
                        .trim();
                exec(c, "INSERT INTO maintenance_reminders"
                        + " (maintenance_plan_id, asset_id, customer_id,"
                        + " last_service_at, next_due_on,"
                        + " next_due_mileage, last_notified_at, status)"
                        + " VALUES (?,?,?,?,?,?,?,?)",
                        plan, asset,
                        cid.isEmpty() ? null : ref("customers", cid),
                        datePart(row.get("DateFinished")),
                        datePart(row.get("DateDue")),
                        nonNegInt(row.get("Mileage")),
                        timestamp(row.get("DateSent")),
                        yes(row, "Sent") ? "done" : "active");
                rmapped++;
            }
        }
        System.out.printf("tblReminders: %d mapped, %d retained only in"
                + " source%n", mapped, count - mapped);
        System.out.printf("tblRemindersSet: %d mapped, %d retained only"
                + " in source%n", rmapped, rcount - rmapped);
    }

    /** Banking CW* family (fx-import-banking-cw-family; migration
     *  0022): the check-writer masters the banking module READS —
     *  tblCWTypeofAccount -> bank_account_types (the By-Account-Type
     *  list, BankingService.accountTypes), tblCWBankAccounts ->
     *  bank_accounts (the account master with check-print identity +
     *  statement anchors, BankingService.bankAccounts) and
     *  tblCWPayees -> check_payees (the payee list,
     *  BankingService.payees). Live-MDB census (snap20, probed
     *  2026-12-17): the type table carries 24 rows = 12 unique values
     *  twice each, the account master 2 rows, the payee list 2.
     *  F10: all three targets carry a utf8mb4_unicode_ci unique key
     *  (uq_bank_account_type / uq_bank_account_number /
     *  uq_check_payee), so every seen-set case-folds — the snap20
     *  type table repeats all twelve values verbatim and a second
     *  pass would violate the unique key mid-transaction. Blank NOT
     *  NULL cells (type name, account number, bank name, payee name)
     *  keep the row in source; blank optional text lands NULL (the
     *  service's emptyToNull rule). Starting Check Number is a legacy
     *  DOUBLE against a BIGINT column — whole checks only, the
     *  fraction truncates. The MONEY balance rounds HALF_UP to the
     *  DECIMAL(19,2) column (fitWidth; a genuine Access Currency
     *  cell cannot overflow the integer part). No
     *  external_record_links entries (BankingService owns all three
     *  maintenance surfaces and their ids — the pay_types /
     *  part_groups / labor_track_types precedent). tblCWCheckWriter /
     *  tblCWFirstTime / tblCWPreferences / tblCashDraw are the
     *  scope-decision family (FX-BANKING-CW.md RECOMMENDATION): the
     *  import fills nothing there. */
    private void banking(Database db) throws SQLException, IOException {
        Table types = db.getTable("tblCWTypeofAccount");
        if (types != null) {
            int count = 0;
            int mapped = 0;
            Set<String> seen = new HashSet<>();
            for (Row row : types) {
                count++;
                String name = Objects.toString(row.get("Type of Account"),
                        "").trim();
                if (name.isEmpty()
                        || !seen.add(name.toLowerCase(Locale.ROOT)))
                    continue;
                exec(c, "INSERT INTO bank_account_types (shop_id,"
                        + " type_name) VALUES (?, ?)", shopId, name);
                mapped++;
            }
            System.out.printf("tblCWTypeofAccount: %d mapped, %d"
                    + " retained only in source%n", mapped, count - mapped);
        }
        Table accounts = db.getTable("tblCWBankAccounts");
        if (accounts != null) {
            int count = 0;
            int mapped = 0;
            Set<String> seen = new HashSet<>();
            for (Row row : accounts) {
                count++;
                String number = Objects.toString(
                        row.get("Bank Account Number"), "").trim();
                String bank = Objects.toString(row.get("Bank Name"), "")
                        .trim();
                if (number.isEmpty() || bank.isEmpty()
                        || !seen.add(number.toLowerCase(Locale.ROOT)))
                    continue;
                exec(c, "INSERT INTO bank_accounts (shop_id,"
                        + " account_number, account_type, bank_name,"
                        + " aba_number, street, suite, city,"
                        + " state_province, zip_postal_code, country,"
                        + " contact_name, phone_number, fax_number,"
                        + " starting_check_number, last_statement_date,"
                        + " last_statement_balance)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        shopId, number, textOrNull(row.get("Type")),
                        bank, textOrNull(row.get("ABA Number")),
                        textOrNull(row.get("Street")),
                        textOrNull(row.get("Suite")),
                        textOrNull(row.get("City")),
                        textOrNull(row.get("State/Province")),
                        textOrNull(row.get("Zip/Postal Code")),
                        textOrNull(row.get("Country")),
                        textOrNull(row.get("Contact Name")),
                        textOrNull(row.get("Phone Number")),
                        textOrNull(row.get("Fax Number")),
                        row.get("Starting Check Number") instanceof Number n
                                ? n.longValue() : null,
                        datePart(row.get("Last Bank Statement Date")),
                        row.get("Last Bank Statement Balance")
                                instanceof Number b
                                        ? fitWidth(new BigDecimal(
                                                b.toString()), 19, 2,
                                                "last statement balance")
                                        : null);
                mapped++;
            }
            System.out.printf("tblCWBankAccounts: %d mapped, %d"
                    + " retained only in source%n", mapped, count - mapped);
        }
        Table payees = db.getTable("tblCWPayees");
        if (payees != null) {
            int count = 0;
            int mapped = 0;
            Set<String> seen = new HashSet<>();
            for (Row row : payees) {
                count++;
                String name = Objects.toString(row.get("Payees"), "")
                        .trim();
                if (name.isEmpty()
                        || !seen.add(name.toLowerCase(Locale.ROOT)))
                    continue;
                exec(c, "INSERT INTO check_payees (shop_id, payee_name)"
                        + " VALUES (?, ?)", shopId, name);
                mapped++;
            }
            System.out.printf("tblCWPayees: %d mapped, %d retained only"
                    + " in source%n", mapped, count - mapped);
        }
    }

    /** A legacy text cell as a trimmed nullable value (the
     *  BankingService emptyToNull rule); blank stays unset. Legacy
     *  Text(50)/Text(20) cells cannot exceed the VARCHAR(50) targets,
     *  so no width guard is needed. */
    private static String textOrNull(Object v) {
        String s = Objects.toString(v, "").trim();
        return s.isEmpty() ? null : s;
    }

    /** A legacy datetime's DATE part (the Python reference stores
     *  DateFinished/DateDue as their date). Jackcess hands SHORT_DATE_TIME
     *  cells over as java.time.LocalDateTime (older layouts as
     *  java.util.Date — both land). */
    private static java.sql.Date datePart(Object v) {
        if (v instanceof java.time.LocalDateTime dt)
            return java.sql.Date.valueOf(dt.toLocalDate());
        return v instanceof java.util.Date d
                ? java.sql.Date.valueOf(
                        new java.sql.Date(d.getTime()).toLocalDate())
                : null;
    }

    /** A legacy datetime as its timestamp; null stays null. */
    private static java.sql.Timestamp timestamp(Object v) {
        if (v instanceof java.time.LocalDateTime dt)
            return java.sql.Timestamp.valueOf(dt);
        return v instanceof java.util.Date d
                ? new java.sql.Timestamp(d.getTime()) : null;
    }

    /** A positive legacy interval cell (0/negative/null = no
     *  interval — the ck_maintenance_has_interval rule). */
    private static Integer positiveInt(Object v) {
        return v instanceof Number n && n.intValue() > 0
                ? n.intValue() : null;
    }

    /** A non-negative legacy mileage cell (negative/null unset). */
    private static Integer nonNegInt(Object v) {
        return v instanceof Number n && n.intValue() >= 0
                ? n.intValue() : null;
    }

    /** A legacy year cell (tblCanedHeader EarlyYear/LateYear): a
     *  Number in 1..9999 maps to the SMALLINT year column; 0/negative/null
     *  stays unset — legacy's zero is its "no year" marker (the
     *  laborPrices zero-tier rule). */
    private static Integer yearOrNull(Object v) {
        if (v instanceof Number n) {
            int y = n.intValue();
            if (y >= 1 && y <= 9999) return y;
        }
        return null;
    }

    /** tblLaborTypes LaborRateA–D -> labor_prices tiers A–D against
     *  the shop's seeded price levels (kb/13: 224 rows for snap20 —
     *  the WO labor dropdown's LATHE/MILL $135.00 is tier D). Zero
     *  tiers are unset (stay out) and negatives violate ck_labor_rate
     *  (stay in source) — the reference importer's rules. F10: one
     *  row per (labor_code_id, price_level_id) is structural — a
     *  repeated LaborTypeID is already rejected by uq_labor_code
     *  before this runs, and the four tiers are distinct levels. */
    private void laborPrices(long laborCodeId, Row r) throws SQLException {
        String[][] tiers = {{"LaborRateA","A"},{"LaborRateB","B"},
                {"LaborRateC","C"},{"LaborRateD","D"}};
        for (String[] tier : tiers) {
            if (!(r.get(tier[0]) instanceof Number n)) continue;
            BigDecimal rate = new BigDecimal(n.toString());
            if (rate.signum() <= 0) continue;
            exec(c, "INSERT INTO labor_prices (labor_code_id,"
                    + " price_level_id, hourly_rate) VALUES (?, ?, ?)",
                    laborCodeId, priceLevelIds.get(tier[1]),
                    fitWidth(rate,19,4,"hourly rate"));
        }
    }

    private static BigDecimal zero(Object v) {
        return v instanceof Number ? new BigDecimal(v.toString())
                : BigDecimal.ZERO;
    }
}
