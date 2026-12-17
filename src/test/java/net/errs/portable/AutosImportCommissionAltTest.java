package net.errs.portable;

import com.healthmarketscience.jackcess.ColumnBuilder;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableBuilder;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Timestamp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round-8 wave G import mapping proof: the 0023 columns
 *  (work_order_labor.lcomp/lcomp_date, work_order_parts.pcomp/
 *  pcomp_date/employee_id) and the tblCustomersAlt -> customer_alts
 *  mapping land through the real importer (AutosExchange
 *  --import-mdb), not through dev-DB ambient rows. Fixture shape
 *  mirrors the snap20 census: one LComp'd labor line, one PComp'd
 *  parts line (WorkOrderPartID 25020, 2007-05-07, the single snap20
 *  PComp row) and the two tblCustomersAlt rows (customers 1396/1410).
 */
class AutosImportCommissionAltTest {

    @TempDir
    Path dir;

    private Table table(Database db, String name, String... fields)
            throws IOException {
        var b = new TableBuilder(name);
        for (String f : fields) {
            String[] pair = f.split(":");
            b.addColumn(new ColumnBuilder(pair[0],
                    pair.length == 1 ? DataType.TEXT
                            : DataType.valueOf(pair[1])));
        }
        return b.toTable(db);
    }

    @Test
    void commissionFlagsAndCustomerAltsImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Timestamp lcompDate = Timestamp.valueOf("2026-11-03 09:00:00");
        Timestamp pcompDate = Timestamp.valueOf("2007-05-07 00:00:00");
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            var customers = table(db, "tblCustomers",
                    "CustomerID:LONG", "CompanyName", "ContactFirstName",
                    "ContactLastName", "PhoneNumber", "EmailAddr",
                    "Address", "City", "State", "PostalCode",
                    "CustSince:SHORT_DATE_TIME", "SourceID:LONG",
                    "TaxExempt:BOOLEAN");
            customers
                    .addRow(1396L, "Sullivan Diesel", null, null,
                            "2293193454", null, null, null, null, null,
                            null, null, null);
            customers
                    .addRow(1410L, "Main Co", "Main", "Contact",
                            "555-0100", null, null, null, null, null,
                            null, null, null);
            table(db, "tblVehicles",
                    "Vehicle ID:LONG", "CustomerID:LONG", "Make",
                    "Model", "Year", "VehicleTagID", "Vin", "Color",
                    "Engine", "Trans", "License", "LicState",
                    "Comments", "ManufactureDate:SHORT_DATE_TIME")
                    .addRow(3101L, 1410L, "mack", "CH", "1999",
                            "ALT-VEH", null, null, null, null, null,
                            null, null, null, null);
            table(db, "tblEmployees",
                    "EmployeeId", "Firstname", "Lastname",
                    "Active:BOOLEAN", "OfficePhone")
                    .addRow("E1", "Chief", "Sullivan", true,
                            "2293193454");
            table(db, "tblWorkorders",
                    "WorkorderID", "CustomerID:LONG",
                    "VehicleID:LONG", "EmployeeID", "Status", "Type",
                    "Inprogress:BOOLEAN",
                    "Problem", "Recomandation", "PurchaseOrderNumber",
                    "TaxExempt:BOOLEAN", "DateReceived:SHORT_DATE_TIME",
                    "DateRequired:SHORT_DATE_TIME",
                    "DateFinished:SHORT_DATE_TIME",
                    "DatePickedUp:SHORT_DATE_TIME", "VehicleMilage:LONG",
                    "VehicleMilageOut:LONG", "WOLaborTotal:MONEY",
                    "WOPartsTotal:MONEY", "WOSubletTotal:MONEY",
                    "WOShopTotal:MONEY", "WODisc:MONEY",
                    "WOSubTotal:MONEY", "WOTax:MONEY", "WOTax2:MONEY",
                    "WOTotal:MONEY")
                    .addRow("17950", 1396L, 3101L, "E1", "Completed",
                            null, false, "R and R", null, null, false,
                            null,
                            null, null, null, null, 100L, 100L,
                            new BigDecimal("160.0000"),
                            new BigDecimal("72.7700"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("232.7700"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("232.7700"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("232.7700"));
            var labor = table(db, "tblWOLabor",
                    "LaborID:LONG", "WorkOrderID", "EmployeeID",
                    "LaborTypeID:LONG", "Description", "EstTime:DOUBLE",
                    "ActualTime:DOUBLE", "LaborType", "LaborRate:MONEY",
                    "LaborTotal:MONEY", "LaborTaxable:BOOLEAN",
                    "LWarranty:BOOLEAN", "StartTime:SHORT_DATE_TIME",
                    "StopTime:SHORT_DATE_TIME", "POrder:LONG",
                    "LaborSent:BOOLEAN", "DateSent:SHORT_DATE_TIME",
                    "LaborSent2:BOOLEAN", "DateSent2:SHORT_DATE_TIME",
                    "LaborSent3:BOOLEAN", "DateSent3:SHORT_DATE_TIME",
                    "LComp:BOOLEAN", "LCompDate:SHORT_DATE_TIME");
            // The commissioned line (snap20 has zero LComp
            // rows; the fixture proves the mapping).
            labor
                    .addRow(45L, "17950", "E1", 9L, "R and R", 2.0, 2.0,
                            null, new BigDecimal("80.0000"),
                            new BigDecimal("160.0000"), true, false,
                            null, null, 0L, false, null, false, null,
                            false, null, true, lcompDate);
            // The non-commissioned line keeps the default off.
            labor
                    .addRow(46L, "17950", "E1", 9L, "Oil filter", 0.5,
                            0.5, null, new BigDecimal("80.0000"),
                            new BigDecimal("40.0000"), true, false,
                            null, null, 1L, false, null, false, null,
                            false, null, false, null);
            var parts = table(db, "tblWOParts",
                    "WorkOrderPartID:LONG", "WorkOrderID", "PartID",
                    "PartDescription", "Quantity:DOUBLE", "Price:MONEY",
                    "Cost:MONEY", "CoreAveCost:MONEY", "CoreDep:MONEY",
                    "HazWasteCharge:MONEY", "FET:MONEY",
                    "PartTaxable:BOOLEAN", "CoreTaxable:BOOLEAN",
                    "GroupID:LONG", "VendorID", "PartPONumber",
                    "PWarranty:BOOLEAN", "EmployeeID",
                    "POrder:LONG", "Return:BOOLEAN", "ReturnLocation",
                    "IsTire:BOOLEAN", "TireSize", "PComp:BOOLEAN",
                    "PCompDate:SHORT_DATE_TIME", "WOLaborID:LONG",
                    "RefundTCores:BOOLEAN", "IncludeCore:BOOLEAN",
                    "CoreCheck:BOOLEAN", "HazWasTaxable:BOOLEAN");
            // The single snap20 PComp row (WorkOrderPartID
            // 25020, HOSE,RADIATOR,UPPER 72.77, 2007-05-07,
            // no EmployeeID) plus an employee-attributed line.
            parts
                    .addRow(25020L, "17950", "622-2080-046",
                            "HOSE,RADIATOR,UPPER", 1.0,
                            new BigDecimal("72.7700"),
                            new BigDecimal("53.9000"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("0.0000"), true, false,
                            38L, "0274-01", "", false, null, 0L, false,
                            "", false, "", true, pcompDate, 0L, false,
                            true, false, false);
            parts
                    .addRow(25021L, "17950", "FLT-2000",
                            "Oil filter", 2.0, new BigDecimal("9.5000"),
                            new BigDecimal("6.0000"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("0.0000"),
                            new BigDecimal("0.0000"), true, false,
                            38L, "0274-01", "", false, "E1", 1L, false,
                            "", false, "", false, null, 0L, false,
                            false, false, false);
            var alts = table(db, "tblCustomersAlt",
                    "AltCustomerID:LONG", "CustomerID:LONG",
                    "VehicleID:LONG", "CompanyName",
                    "ContactLastName", "ContactFirstName",
                    "PhoneNumber");
            // snap20 row 1: customer 1396, no vehicle, no
            // company name (Chief Sullivan).
            alts
                    .addRow(1L, 1396L, null, null, "Sullivan",
                            "Chief", "2293193454");
            // snap20 row 2: customer 1410 with a vehicle.
            alts
                    .addRow(2L, 1410L, 3101L, "ALTERNATE COMPANY NAME",
                            "ALTERNATE LAST NAME",
                            "ALTERNATE FIRST NAME", "6666666666");
            // Orphan alt (customer not in the MDB) stays in
            // source — the legacy join is an INNER JOIN.
            alts
                    .addRow(3L, 9999L, null, "Orphan", "X", "Y",
                            "555-0199");
        }

        AutosExchange.run("--import-mdb", source.toString(),
                shop.toString());

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // Labor commission mapping.
            var commissioned = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT lcomp, lcomp_date FROM work_order_labor"
                    + " WHERE description = 'R and R'",
                    rs -> new Object[] { rs.getBoolean(1),
                            rs.getTimestamp(2) });
            assertTrue((Boolean) commissioned[0],
                    "LComp=true imports as lcomp");
            assertEquals(lcompDate, commissioned[1],
                    "LCompDate imports as lcomp_date");
            var plain = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT lcomp, lcomp_date FROM work_order_labor"
                    + " WHERE description = 'Oil filter'",
                    rs -> new Object[] { rs.getBoolean(1),
                            rs.getTimestamp(2) });
            assertFalse((Boolean) plain[0],
                    "LComp=false keeps the default off");
            assertNull(plain[1], "no LCompDate stays NULL");

            // Parts commission mapping + the line-level employee.
            var hose = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT pcomp, pcomp_date, employee_id"
                    + " FROM work_order_parts"
                    + " WHERE description = 'HOSE,RADIATOR,UPPER'",
                    rs -> new Object[] { rs.getBoolean(1),
                            rs.getTimestamp(2), rs.getObject(3) });
            assertTrue((Boolean) hose[0], "PComp=true imports as pcomp");
            assertEquals(pcompDate, hose[1],
                    "PCompDate imports as pcomp_date");
            assertNull(hose[2],
                    "the snap20 PComp row carries no EmployeeID");
            var filter = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT pcomp, employee_id FROM work_order_parts"
                    + " WHERE description = 'Oil filter'",
                    rs -> new Object[] { rs.getBoolean(1),
                            rs.getObject(2) });
            assertFalse((Boolean) filter[0],
                    "PComp=false keeps the default off");
            assertNotNull(filter[1],
                    "the line-level EmployeeID imports (0023 column)");
            assertEquals(
                    net.errs.engine.EngineDb.querySingle(c,
                            "SELECT employee_id FROM employees"
                            + " WHERE first_name = 'Chief'",
                            rs -> rs.getLong(1)),
                    filter[1],
                    "the parts employee_id resolves through the "
                    + "employee mapping");

            // customer_alts mapping (the two snap20 rows land, the
            // orphan stays in source).
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM customer_alts",
                    rs -> rs.getLong(1)),
                    "only mapped-customer alts import");
            var chief = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT customer_id, company_name,"
                    + " contact_first_name, contact_last_name,"
                    + " phone_number, vehicle_id FROM customer_alts"
                    + " WHERE contact_last_name = 'Sullivan'",
                    rs -> new Object[] { rs.getLong(1),
                            rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5),
                            rs.getObject(6) });
            assertEquals(
                    net.errs.engine.EngineDb.querySingle(c,
                            "SELECT customer_id FROM customers"
                            + " WHERE company_name = 'Sullivan Diesel'",
                            rs -> rs.getLong(1)),
                    chief[0],
                    "the alt customer_id resolves through the customer "
                    + "mapping (local id, not the legacy CustomerID)");
            assertNull(chief[1], "alt company name is optional");
            assertEquals("Chief", chief[2]);
            assertEquals("Sullivan", chief[3]);
            assertEquals("2293193454", chief[4]);
            assertNull(chief[5], "snap20 row 1 has no vehicle");
            var altCo = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT company_name, contact_first_name,"
                    + " contact_last_name, phone_number, vehicle_id"
                    + " FROM customer_alts"
                    + " WHERE company_name = 'ALTERNATE COMPANY NAME'",
                    rs -> new Object[] { rs.getString(1),
                            rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getObject(5) });
            assertEquals("ALTERNATE FIRST NAME", altCo[1]);
            assertEquals("ALTERNATE LAST NAME", altCo[2]);
            assertEquals("6666666666", altCo[3]);
            Long asset = (Long) net.errs.engine.EngineDb.querySingle(c,
                    "SELECT asset_id FROM assets"
                    + " WHERE unit_number = 'ALT-VEH'",
                    rs -> rs.getLong(1));
            assertEquals(asset, altCo[4],
                    "the alt vehicle_id resolves through the asset "
                    + "mapping");
            // The external record link carries the legacy key.
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'customer_alt'"
                    + " AND external_table = 'tblCustomersAlt'",
                    rs -> rs.getLong(1)));
        }
    }
}