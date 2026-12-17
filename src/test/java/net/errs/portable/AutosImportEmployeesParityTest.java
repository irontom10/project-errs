package net.errs.portable;

import com.healthmarketscience.jackcess.ColumnBuilder;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.Row;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableBuilder;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** fx-employee-parity import proof: the 0024 legacy employee columns
 *  and the tblPRPayType -> pay_types mapping land through the real
 *  importer (AutosExchange --import-mdb), not through dev-DB ambient
 *  rows. Fixture shape mirrors the snap20 census: E11 (MICHEAL
 *  JOHNSON — the one snap20 employee with address/CSZ/home phone/
 *  comments), E3 (JESSE A MCLEOD — middlename + birth date), the
 *  blank-key row and the dangling-pay-type row that reproduce the
 *  row-drop dispositions, plus the duplicate-PayDesc row that
 *  uq_pay_type_desc must keep in source. */
class AutosImportEmployeesParityTest {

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

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2)
            m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test
    void employeeParityColumnsAndPayTypesImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Timestamp hireE11 = Timestamp.valueOf("2005-06-01 00:00:00");
        Timestamp birthE3 = Timestamp.valueOf("2003-04-02 00:00:00");
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            // The required masters (read() rejects a missing one);
            // empty is enough for the employee/pay-type proof.
            table(db, "tblCustomers", "CustomerID:LONG",
                    "CompanyName", "ContactFirstName", "ContactLastName",
                    "PhoneNumber", "EmailAddr", "Address", "City",
                    "State", "PostalCode", "CustSince:SHORT_DATE_TIME",
                    "SourceID:LONG", "TaxExempt:BOOLEAN");
            table(db, "tblVehicles", "Vehicle ID", "CustomerID:LONG",
                    "Make", "Model", "Year", "VehicleTagID", "Vin",
                    "Color", "Engine", "Trans", "License", "LicState",
                    "Comments", "ManufactureDate:SHORT_DATE_TIME");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "VehicleID:LONG", "EmployeeID", "Status", "Type",
                    "Inprogress:BOOLEAN");
            // Every column the importer reads (jackcess census of
            // tblEmployees, research copy 2026-12-17).
            table(db, "tblEmployees",
                    "EmployeeId", "PayTypeID:LONG", "Supervisor",
                    "SearchKey", "Firstname", "Middlename", "Lastname",
                    "Addr1", "Addr2", "City", "State", "country", "Zip",
                    "SSNNo", "OfficePhone", "Officephone/fax",
                    "Officephone/data", "HomePhone", "SexMale:BOOLEAN",
                    "BirthDate:SHORT_DATE_TIME",
                    "HireDate:SHORT_DATE_TIME",
                    "TerminationDate:SHORT_DATE_TIME",
                    "LastReview:SHORT_DATE_TIME",
                    "NextReview:SHORT_DATE_TIME", "EmergNotify",
                    "Pay:MONEY", "EEOClass:INT", "CurrentStatus",
                    "Comments", "Active:BOOLEAN");
            var employees = db.getTable("tblEmployees");
            // snap20 E11: the address/CSZ/home-phone/comments shape.
            employees.addRowFromMap(row(
                    "EmployeeId", "E11", "PayTypeID", 16L,
                    "Supervisor", "TONY", "SearchKey", null,
                    "Firstname", "MICHEAL", "Middlename", null,
                    "Lastname", "JOHNSON", "Addr1", "212 WEST 1ST. AVE",
                    "Addr2", null, "City", "ALBANY", "State", "GA",
                    "country", null, "Zip", "31701", "SSNNo",
                    "256863225", "OfficePhone", null, "Officephone/fax",
                    null, "Officephone/data", null, "HomePhone",
                    "2292913542", "SexMale", true, "BirthDate", null,
                    "HireDate", hireE11, "TerminationDate", null,
                    "LastReview", null, "NextReview", null,
                    "EmergNotify", null, "Pay", new BigDecimal("9.0000"),
                    "EEOClass", 0, "CurrentStatus", null, "Comments",
                    "CELL 291-3542", "Active", true));
            // snap20 E3: middlename + birth date (the grid's
            // "JESSE A MCLEOD" name shape).
            employees.addRowFromMap(row(
                    "EmployeeId", "E3", "PayTypeID", 16L,
                    "Supervisor", "Tony", "SearchKey", null,
                    "Firstname", "JESSE", "Middlename", "A",
                    "Lastname", "MCLEOD", "Addr1", null, "Addr2", null,
                    "City", "Albany", "State", "Ga", "country", null,
                    "Zip", "31721", "SSNNo", "000000000",
                    "OfficePhone", null, "Officephone/fax", null,
                    "Officephone/data", null, "HomePhone", null,
                    "SexMale", true, "BirthDate", birthE3, "HireDate",
                    birthE3, "TerminationDate", null, "LastReview",
                    null, "NextReview", null, "EmergNotify", null,
                    "Pay", new BigDecimal("20.0000"), "EEOClass", 0,
                    "CurrentStatus", null, "Comments", null, "Active",
                    true));
            // Blank key: the generic loop's row-drop disposition.
            employees.addRowFromMap(row(
                    "EmployeeId", "", "PayTypeID", 16L, "Supervisor",
                    null, "SearchKey", null, "Firstname", "Blank",
                    "Middlename", null, "Lastname", "Key", "Addr1",
                    null, "Addr2", null, "City", null, "State", null,
                    "country", null, "Zip", null, "SSNNo", null,
                    "OfficePhone", null, "Officephone/fax", null,
                    "Officephone/data", null, "HomePhone", null,
                    "SexMale", true, "BirthDate", null, "HireDate",
                    null, "TerminationDate", null, "LastReview", null,
                    "NextReview", null, "EmergNotify", null, "Pay",
                    new BigDecimal("0.0000"), "EEOClass", 0,
                    "CurrentStatus", null, "Comments", null, "Active",
                    true));
            // Dangling pay type + no hire date (the FUEL shape):
            // pay_type_id stays NULL, dates stay NULL.
            employees.addRowFromMap(row(
                    "EmployeeId", "E99", "PayTypeID", 99L, "Supervisor",
                    null, "SearchKey", null, "Firstname", "FUEL",
                    "Middlename", null, "Lastname", "FUEL", "Addr1",
                    null, "Addr2", null, "City", null, "State", null,
                    "country", null, "Zip", null, "SSNNo", null,
                    "OfficePhone", null, "Officephone/fax", null,
                    "Officephone/data", null, "HomePhone", null,
                    "SexMale", true, "BirthDate", null, "HireDate",
                    null, "TerminationDate", null, "LastReview", null,
                    "NextReview", null, "EmergNotify", null, "Pay",
                    null, "EEOClass", 0, "CurrentStatus", null,
                    "Comments", null, "Active", true));
            // tblPRPayType: the pay-type master (snap20 shape) plus
            // the duplicate-PayDesc row uq_pay_type_desc keeps out.
            var payTypes = table(db, "tblPRPayType",
                    "PayTypeID:LONG", "PayDesc", "ShortName",
                    "Frequency:LONG", "HoursPerUnit:DOUBLE",
                    "SysPayType:INT", "W2BoxCode:INT",
                    "OTEnabled:BOOLEAN", "OTQuantity:DOUBLE",
                    "OTRate:DOUBLE", "OTPayTypeID:LONG",
                    "DefaultExpAcct:LONG");
            payTypes.addRowFromMap(row("PayTypeID", 16L, "PayDesc",
                    "Hourly", "ShortName", "Hourly", "Frequency", 1L,
                    "HoursPerUnit", 1.0, "SysPayType", 2, "W2BoxCode",
                    1, "OTEnabled", true, "OTQuantity", 40.0, "OTRate",
                    1.5, "OTPayTypeID", 24L, "DefaultExpAcct", 173L));
            payTypes.addRowFromMap(row("PayTypeID", 31L, "PayDesc",
                    "Piece-rate Pay", "ShortName", "PiecRate",
                    "Frequency", 1L, "HoursPerUnit", 0.0, "SysPayType",
                    1, "W2BoxCode", 1, "OTEnabled", false, "OTQuantity",
                    0.0, "OTRate", 0.0, "OTPayTypeID", 0L,
                    "DefaultExpAcct", 173L));
            payTypes.addRowFromMap(row("PayTypeID", 32L, "PayDesc",
                    "Cash", "ShortName", "Cash", "Frequency", 1L,
                    "HoursPerUnit", 1.0, "SysPayType", 1, "W2BoxCode",
                    1, "OTEnabled", false, "OTQuantity", 0.0, "OTRate",
                    0.0, "OTPayTypeID", 0L, "DefaultExpAcct", 173L));
            payTypes.addRowFromMap(row("PayTypeID", 99L, "PayDesc",
                    "Hourly", "ShortName", "Dup", "Frequency", 1L,
                    "HoursPerUnit", 1.0, "SysPayType", 1, "W2BoxCode",
                    1, "OTEnabled", false, "OTQuantity", 0.0, "OTRate",
                    0.0, "OTPayTypeID", 0L, "DefaultExpAcct", 173L));
        }

        AutosExchange.run("--import-mdb", source.toString(),
                shop.toString());

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // Pay types: three distinct descs land; the duplicate
            // "Hourly" row stays in source (4 source rows -> 3).
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM pay_types",
                    rs -> rs.getLong(1)),
                    "the duplicate PayDesc row stays in source");
            // Employees: the blank-key row stays in source (4 source
            // rows -> 3 mapped) — the TASK-step-3 row-drop shape.
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM employees",
                    rs -> rs.getLong(1)),
                    "the blank EmployeeId row stays in source");
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'employee'",
                    rs -> rs.getLong(1)),
                    "every mapped employee carries the legacy link");

            // snap20 E11 shape: every legacy field lands.
            var e11 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT e.middle_name, e.supervisor,"
                    + " e.address_line1, e.city, e.state, e.zip,"
                    + " e.home_phone, e.ssn, e.comments, e.pay,"
                    + " e.hire_date, e.sex_male, pt.pay_desc"
                    + " FROM employees e LEFT JOIN pay_types pt"
                    + " ON pt.pay_type_id = e.pay_type_id"
                    + " WHERE e.employee_code = 'E11'",
                    rs -> new Object[] { rs.getString(1),
                            rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getString(7),
                            rs.getString(8), rs.getString(9),
                            rs.getBigDecimal(10), rs.getString(11),
                            rs.getObject(12), rs.getString(13) });
            assertNull(e11[0], "no Middlename stays NULL");
            assertEquals("TONY", e11[1]);
            assertEquals("212 WEST 1ST. AVE", e11[2]);
            assertEquals("ALBANY", e11[3]);
            assertEquals("GA", e11[4]);
            assertEquals("31701", e11[5]);
            assertEquals("2292913542", e11[6]);
            assertEquals("256863225", e11[7]);
            assertEquals("CELL 291-3542", e11[8]);
            assertEquals(0, new BigDecimal("9.00").compareTo(
                    (BigDecimal) e11[9]), "the legacy Pay lands");
            assertEquals("2005-06-01", e11[10],
                    "HireDate lands as a DATE");
            assertTrue((Boolean) e11[11], "SexMale lands");
            assertEquals("Hourly", e11[12],
                    "pay_type_id resolves through the pay-type map");

            // snap20 E3 shape: middlename + birth date.
            var e3 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT middle_name, birth_date, hire_date, pay"
                    + " FROM employees WHERE employee_code = 'E3'",
                    rs -> new Object[] { rs.getString(1),
                            rs.getString(2), rs.getString(3),
                            rs.getBigDecimal(4) });
            assertEquals("A", e3[0], "Middlename lands");
            assertEquals("2003-04-02", e3[1]);
            assertEquals("2003-04-02", e3[2]);
            assertEquals(0, new BigDecimal("20.00").compareTo(
                    (BigDecimal) e3[3]));

            // The dangling pay type + missing dates stay NULL.
            var e99 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT pay_type_id, hire_date, pay, ssn"
                    + " FROM employees WHERE employee_code = 'E99'",
                    rs -> new Object[] { rs.getObject(1),
                            rs.getString(2), rs.getBigDecimal(3),
                            rs.getString(4) });
            assertNull(e99[0], "an unmapped PayTypeID stays NULL");
            assertNull(e99[1], "no HireDate stays NULL");
            assertNull(e99[2], "no Pay stays NULL");
            assertNull(e99[3], "no SSN stays NULL");
        }
    }
}