package net.errs.portable;

import com.healthmarketscience.jackcess.*;
import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.math.BigDecimal;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class EnginePortableTest {
    @TempDir Path dir;
    Path source, shop, output;

    private Table table(Database db,String name,String... fields) throws IOException {
        var b=new TableBuilder(name);
        for (String f:fields) {
            String[] pair=f.split(":");
            b.addColumn(new ColumnBuilder(pair[0],pair.length==1?DataType.TEXT:DataType.valueOf(pair[1])));
        }
        return b.toTable(db);
    }

    @BeforeEach void fixture() throws Exception {
        source=dir.resolve("source.mdb");
        shop=dir.resolve("new shop");
        output=dir.resolve("result.mdb");
        try (var db=DatabaseBuilder.create(Database.FileFormat.V2000,source.toFile())) {
            table(db,"tblCustomers","CustomerID:LONG","CompanyName","ContactLastName","InternalComments:MEMO","CreditLim:MONEY")
                .addRow(43,"Alpha",null,"first\nsecond",new BigDecimal("4000.0000"));
            table(db,"tblVehicles","Vehicle ID:LONG","CustomerID:LONG","Vin").addRow(17,43,"ABC");
            table(db,"tblWorkorders","WorkorderID","CustomerID:LONG","VehicleID:LONG","Problem:MEMO","Status","WOTotal:MONEY")
                .addRow("17950",43,17,"Lights","Completed",new BigDecimal("128.0400"));
            table(db,"tblWOLabor","LaborID:LONG","WorkOrderID","Description","LaborRate:MONEY")
                .addRow(45,"17950","Test",new BigDecimal("135.0000"));
            table(db,"tblParts","PartID","PartDescription").addRow("001","Filter");
            var woparts = table(db,"tblWOParts","WorkOrderPartID:LONG","WorkOrderID","PartID","Quantity:LONG","Price:MONEY");
            woparts.addRow(37,"17950","001",2,new BigDecimal("5.1234"));
            woparts.addRow(38,"17950","001",0,new BigDecimal("1.00"));
            table(db,"tblEmployees","EmployeeId","Firstname").addRow("E5","Tech");
            var vendors = table(db,"tblVendors","VendorID","CompanyName","LookupCode");
            vendors.addRow("V1","Vendor","PARTS");
            vendors.addRow("V2","Vendor Two","PARTS");
            table(db,"other","unknown").addRow("preserve");
        }
    }

    Connection connect() throws Exception {
        return DriverManager.getConnection(PortableStore.url(shop),"sa","");
    }
    void load() throws Exception { AutosExchange.run("--import-mdb",source.toString(),shop.toString()); }
    void save() throws Exception { AutosExchange.run("--export-mdb",shop.toString(),output.toString()); }

    @Test void firstRunAndRestart() throws Exception {
        try (var c=connect(); var s=c.createStatement()) {
            PortableStore.initialize(c);
            s.execute("UPDATE shops SET name='Test'");
        }
        try (var c=connect(); var s=c.createStatement()) {
            PortableStore.initialize(c);
            try (var r=s.executeQuery("SELECT name,(SELECT COUNT(*) FROM ledger_accounts) FROM shops")) {
                assertTrue(r.next());
                assertEquals("Test",r.getString(1));
                assertEquals(13,r.getInt(2));
                assertFalse(r.next());
            }
        }
    }

    @Test void roundTrip() throws Exception {
        byte[] before=Files.readAllBytes(source);
        load();
        save();
        assertEquals(-1,Files.mismatch(source,output));
        Files.delete(output);
        try (var c=connect(); var s=c.createStatement()) {
            try (var r=s.executeQuery("SELECT unit_price FROM work_order_parts JOIN work_orders USING(work_order_id) WHERE work_orders.work_order_id=17950")) {
                assertTrue(r.next());
                assertEquals(new BigDecimal("5.1234"),r.getBigDecimal(1));
            }
            s.execute("UPDATE customers SET company_name='New Ω',internal_comments=NULL");
            var ds=new org.h2.jdbcx.JdbcDataSource();
            ds.setURL(PortableStore.url(shop));
            ds.setUser("sa");
            var wo=new net.errs.engine.workorder.WorkOrderService(new net.errs.engine.EngineDb(ds),1,
                    null,null,null,net.errs.engine.workorder.WoCalculator.TaxPolicy.ON_GROSS);
            assertEquals(new BigDecimal("128.0400"),wo.displayTotals(c,17950).grandTotal());
            assertThrows(net.errs.engine.ErrsException.State.class,()->wo.complete(17950,true,null,"NET30"));
            wo.updateComplaint(17950,"Repaired");
        }
        save();
        assertArrayEquals(before,Files.readAllBytes(source));
        try (var db=DatabaseBuilder.open(output.toFile())) {
            Row row=db.getTable("tblCustomers").iterator().next();
            assertEquals("New Ω",row.get("CompanyName"));
            assertEquals(43,row.get("CustomerID"));
            assertNull(row.get("InternalComments"));
            assertEquals("preserve",db.getTable("other").iterator().next().get("unknown"));
            Row wo=db.getTable("tblWorkorders").iterator().next();
            assertEquals("Repaired",wo.get("Problem"));
            assertEquals(new BigDecimal("128.0400"),wo.get("WOTotal"));
        }
        AutosExchange.run("--import-mdb",output.toString(),dir.resolve("second").toString());
    }

    @Test void failsClosed() throws Exception {
        load();
        assertThrows(FileAlreadyExistsException.class,this::load);
        try (var c=connect(); var s=c.createStatement()) {
            s.execute("UPDATE work_order_parts SET quantity=7");
        }
        assertTrue(assertThrows(IOException.class,this::save).getMessage().contains("work_order_parts"));
        assertFalse(Files.exists(output));
        Files.writeString(output,"existing");
        assertThrows(FileAlreadyExistsException.class,this::save);
        assertEquals("existing",Files.readString(output));
    }

    @Test void rejectsOtherAccessFiles() throws Exception {
        Files.delete(source);
        try (var db=DatabaseBuilder.create(Database.FileFormat.V2000,source.toFile())) {
            table(db,"unrelated","id");
        }
        assertThrows(IOException.class,this::load);
        assertFalse(Files.exists(shop));
    }

    @Test void postWorkOrder() throws Exception {
        var ds=new org.h2.jdbcx.JdbcDataSource();
        ds.setURL(PortableStore.url(shop));
        ds.setUser("sa");
        try (var c=ds.getConnection(); var s=c.createStatement()) {
            PortableStore.initialize(c);
            s.execute("INSERT INTO customers(company_name) VALUES('Test')");
            var slots=java.util.Map.of("checking","1000","laborRevenue","3020","ar","1040",
                    "woTotal","3010","salesTax","2030","shopSupplies","3080","discounts","3090",
                    "partsRevenue","3060","partsCog","5010","subletRevenue","3070");
            var engine=new net.errs.engine.ErrsEngine(ds,new net.errs.engine.ErrsEngine.Config(1,slots,1,
                    net.errs.engine.inventory.InventoryService.NegativePolicy.REJECT,
                    net.errs.engine.workorder.WoCalculator.TaxPolicy.ON_GROSS));
            engine.accounts();
            var wo=engine.workOrders();
            long id=wo.createWo("1001",1,null,null,BigDecimal.ZERO,false,"Lights",java.time.LocalDateTime.now());
            wo.addLabor(id,"Repair",BigDecimal.ONE,new BigDecimal("165.00"),false,null,null,false);
            wo.complete(id,true,null,"NET30");
            try (var r=s.executeQuery("SELECT SUM(debit), SUM(credit) FROM journal_lines")) {
                assertTrue(r.next());
                assertEquals(new BigDecimal("165.00"),r.getBigDecimal(1));
                assertEquals(r.getBigDecimal(1),r.getBigDecimal(2));
            }
            assertThrows(AssertionError.class,()->engine.db().inTx(conn->{
                net.errs.engine.EngineDb.exec(conn,"DELETE FROM journal_lines");
                throw new AssertionError();
            }));
            try (var r=s.executeQuery("SELECT COUNT(*) FROM journal_lines")) {
                assertTrue(r.next());
                assertTrue(r.getLong(1)>0);
            }
        }
    }

    /** The CLI import keeps the default company reading: the fixture
     *  customer "Alpha" has a name and no contact, so it is a business
     *  and the choice persists per shop. */
    @Test void customerNameChoiceDefaultsToCompany() throws Exception {
        load();
        try (var c=connect(); var s=c.createStatement()) {
            try (var r=s.executeQuery(
                    "SELECT customer_kind,(SELECT pref_value FROM shop_preferences"
                    + " WHERE shop_id=1 AND pref_key='importCustomerNames')"
                    + " FROM customers WHERE company_name='Alpha'")) {
                assertTrue(r.next());
                assertEquals("business",r.getString(1));
                assertEquals("company",r.getString(2));
            }
        }
    }

    /** The person reading: a name without a contact person is a
     *  person; the choice persists for audit. */
    @Test void personNameChoiceTreatsLoneNamesAsPersons() throws Exception {
        Path person=dir.resolve("person-shop");
        try (var c=java.sql.DriverManager.getConnection(
                PortableStore.url(person),"sa","")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c,1);
            AutosExchange.importSnapshot(c,source,"person");
        }
        try (var c=java.sql.DriverManager.getConnection(
                PortableStore.url(person),"sa","");
             var s=c.createStatement()) {
            try (var r=s.executeQuery(
                    "SELECT customer_kind,(SELECT pref_value FROM shop_preferences"
                    + " WHERE shop_id=1 AND pref_key='importCustomerNames')"
                    + " FROM customers WHERE company_name='Alpha'")) {
                assertTrue(r.next());
                assertEquals("person",r.getString(1));
                assertEquals("person",r.getString(2));
            }
        }
    }

    /** The legacy credit limit (tblCustomers.CreditLim) carries over
     *  to customers.credit_limit; the fixture's 4000.0 limit lands.
     *  The column is import-only (not in the editable mapping, like
     *  tax_exempt), so the round-trip byte equality still holds. */
    @Test void customerCreditLimitCarriesOver() throws Exception {
        load();
        try (var c=connect(); var s=c.createStatement();
             var r=s.executeQuery(
                     "SELECT credit_limit FROM customers"
                     + " WHERE company_name='Alpha'")) {
            assertTrue(r.next());
            assertEquals(0, r.getBigDecimal(1)
                    .compareTo(new BigDecimal("4000.00")));
        }
    }

    /** The legacy LookupCode is a category tag repeated across
     *  hundreds of rows (236x 'PARTS' in the real 20260129 MDB);
     *  mapping it to vendor_code collided with uq_vendor_code on the
     *  second row. The reference import (tools/import_history.py,
     *  kb/13) uses the source VendorID, which is the unique key. */
    @Test void vendorCodeIsTheVendorIdNotTheLookupCode() throws Exception {
        load();
        try (var c=connect(); var s=c.createStatement();
             var r=s.executeQuery(
                     "SELECT vendor_code FROM vendors ORDER BY vendor_code")) {
            assertTrue(r.next());
            assertEquals("V1", r.getString(1));
            assertTrue(r.next());
            assertEquals("V2", r.getString(1));
            assertFalse(r.next());
        }
    }

    /** ck_wo_part_quantity (MySQL dev schema): quantity <> 0. The
     *  reference import skips zero-quantity rows — they stay in
     *  source — and keeps negatives (returns). The skip must happen
     *  before the line counter so retained rows keep contiguous line
     *  numbers. The H2 portable schema carries no such constraint, so
     *  only the skip behaviour pins the contract here. */
    @Test void zeroQuantityWorkOrderPartIsSkipped() throws Exception {
        load();
        try (var c=connect(); var s=c.createStatement();
             var r=s.executeQuery("SELECT COUNT(*), MIN(line_number),"
                     + " MAX(line_number) FROM work_order_parts")) {
            assertTrue(r.next());
            assertEquals(1, r.getInt(1));
            assertEquals(1, r.getInt(2));
            assertEquals(1, r.getInt(3));
        }
    }
}
