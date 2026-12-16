package net.errs.portable;

import com.healthmarketscience.jackcess.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.util.*;
import static net.errs.engine.EngineDb.exec;

/** Offline exchange. Operate on staging copies; publish only after closing and verifying them. */
public final class AutosExchange {
    private AutosExchange() {}

    public static void run(String... args) throws Exception {
        if (args.length!=3) throw new IllegalArgumentException("Usage: --import-mdb source.mdb new-directory | --export-mdb directory output.mdb");
        Path a = Path.of(args[1]).toAbsolutePath().normalize();
        Path b = Path.of(args[2]).toAbsolutePath().normalize();
        if (args[0].equals("--import-mdb")) importShop(a,b);
        else if (args[0].equals("--export-mdb")) exportShop(a,b);
        else throw new IllegalArgumentException(args[0]);
    }

    private static void importShop(Path source, Path target) throws Exception {
        if (!Files.isRegularFile(source)) throw new IOException("Expected an offline MDB file");
        if (Files.exists(target)) throw new FileAlreadyExistsException(target.toString());
        Path dir = Files.createTempDirectory(target.getParent(),".errs-import-");
        Path snapshot = dir.resolve("snapshot.mdb");
        try {
            Files.copy(source,snapshot);
            try (Connection c=DriverManager.getConnection(PortableStore.url(dir),"sa","")) {
                PortableStore.initialize(c);
                // Numbered migrations before the baseline fingerprint is
                // taken, so a CLI-imported shop exports without spurious
                // schema_migrations drift (shop 1: the CLI always imports
                // into the seeded shop of a fresh store).
                MigrationRunner.run(c,1);
                importSnapshot(c,snapshot);
            }
            Files.delete(snapshot);
            Files.move(dir,target);
            System.out.println("Imported historical projections. Ledger, balances and inventory are NOT reconciled.");
        } finally {
            if (Files.exists(dir)) {
                try (var files=Files.list(dir)) {
                    for (Path p:files.toList()) Files.delete(p);
                }
                Files.delete(dir);
            }
        }
    }

    /** The CLI and the owner setup page use the same all-or-nothing importer. */
    static void importSnapshot(Connection c, Path snapshot) throws Exception {
        importSnapshot(c, snapshot, "company");
    }

    /** Same import with the customer name choice ('company' or
     *  'person'); the choice persists per shop for audit. */
    static void importSnapshot(Connection c, Path snapshot,
                               String customerNames) throws Exception {
        importSnapshot(c, snapshot, customerNames, 1);
    }

    /** Same import for the served shop: business rows the importer stamps
     *  with a shop id (work orders) and the persisted import choice land
     *  under {@code shopId}, not the portable baseline shop 1. The app
     *  profile serves shops other than 1 (errs.shop-id). */
    static void importSnapshot(Connection c, Path snapshot,
                               String customerNames, long shopId) throws Exception {
        if (!c.getAutoCommit()) throw new SQLException("A dedicated connection is required");
        c.setAutoCommit(false);
        try {
            try (var db=open(snapshot,true)) {
                new AutosImport(c, customerNames, shopId).read(db);
            }
            try (var p=c.prepareStatement("INSERT INTO mdb_source VALUES(1,?,?)");
                 var in=Files.newInputStream(snapshot)) {
                p.setBinaryStream(1,in);
                p.setString(2,hash(snapshot));
                p.executeUpdate();
            }
            net.errs.internal.system.ShopPreferences.write(c, shopId,
                    java.util.Map.of("importCustomerNames", customerNames));
            for (var item : fingerprints(c).entrySet())
                exec(c,"INSERT INTO mdb_baseline VALUES(?,?)",item.getKey(),item.getValue());
            c.commit();
        } catch (Exception | Error e) {
            c.rollback();
            throw e;
        }
    }

    private static Database open(Path path, boolean readOnly) throws IOException {
        Database db = new DatabaseBuilder(path.toFile()).setReadOnly(readOnly).open();
        db.setDateTimeType(DateTimeType.LOCAL_DATE_TIME);
        return db;
    }

    private static String hash(Path file) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        try (var in=new DigestInputStream(Files.newInputStream(file),digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // All business columns except the explicitly reversible ones must remain unchanged.
    static Map<String,String> fingerprints(Connection c) throws Exception {
        Map<String,String> result=new TreeMap<>();
        try (var p=c.prepareStatement("SELECT table_name FROM information_schema.tables WHERE table_schema=? AND table_type='BASE TABLE'")) {
            p.setString(1,ImportController.currentSchema(c));
            try (var tables=p.executeQuery()) {
                while (tables.next()) {
                    String table=tables.getString(1);
                    if (Set.of("errs_audit_events","shop_users","shop_user_permissions","mdb_source","mdb_baseline").contains(table)) continue;
                    if (!table.matches("[a-z0-9_]+")) throw new IOException("Unexpected table " + table);
                    Set<String> skip=new HashSet<>();
                    if (table.equals("shops")) skip.add("auth_initialized");
                    for (var m:AutosImport.TABLES) if (m.target().equals(table)) {
                        skip.addAll(m.editable().keySet());
                        skip.add("updated_at");
                    }
                    var digest=MessageDigest.getInstance("SHA-256");
                    // MariaDB rejects positional ordinals beyond the
                    // select-list width ("Unknown column '2'"): the
                    // single-column marker tables (errs_test_environment,
                    // _mig_0018_wide_source) killed the import-support
                    // wipe-import at this step, where H2 absorbs them.
                    // The arity comes from the table itself; ordering a
                    // single-column table by its only column leaves ties
                    // identical rows, so the digest stays stable.
                    int width;
                    try (var s0=c.createStatement();
                         var w=s0.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
                        width=w.getMetaData().getColumnCount();
                    }
                    try (var out=new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),digest));
                         var s=c.createStatement();
                         var rows=s.executeQuery("SELECT * FROM " + table
                                 + (table.equals("schema_migrations") ? " WHERE version <> 'portable-auth-011'" : "")
                                 + (width>=2 ? " ORDER BY 1,2" : " ORDER BY 1"))) {
                        var meta=rows.getMetaData();
                        while (rows.next()) {
                            for (int i=1;i<=meta.getColumnCount();i++) {
                                if (skip.contains(meta.getColumnName(i))) continue;
                                byte[] data=rows.getString(i)==null?null:rows.getString(i).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                                out.writeInt(data==null?-1:data.length);
                                if (data!=null) out.write(data);
                            }
                        }
                    }
                    result.put(table,HexFormat.of().formatHex(digest.digest()));
                }
            }
        }
        return result;
    }

    private static void exportShop(Path dir, Path target) throws Exception {
        if (Files.exists(target)) throw new FileAlreadyExistsException(target.toString());
        Path temp=Files.createTempFile(target.getParent(),".errs-export-",".mdb");
        try (Connection c=DriverManager.getConnection(PortableStore.url(dir)+";IFEXISTS=TRUE;ACCESS_MODE_DATA=r","sa","");
             var s=c.createStatement()) {
            String sha;
            try (var r=s.executeQuery("SELECT original,sha256 FROM mdb_source WHERE id=1")) {
                if (!r.next()) throw new IOException("This shop has no imported Autos2000 template");
                sha=r.getString(2);
                try (var in=r.getBinaryStream(1)) { Files.copy(in,temp,StandardCopyOption.REPLACE_EXISTING); }
            }
            if (!hash(temp).equals(sha)) throw new IOException("MDB checksum mismatch");
            var now=fingerprints(c);
            var changed=new TreeSet<>(now.keySet());
            try (var r=s.executeQuery("SELECT * FROM mdb_baseline")) {
                while (r.next()) {
                    if (r.getString(2).equals(now.get(r.getString(1)))) changed.remove(r.getString(1));
                    else changed.add(r.getString(1));
                }
            }
            if (!changed.isEmpty()) throw new IOException("Unsupported changes in " + changed + ". No MDB written.");
            int edits;
            try (var db=open(temp,false)) { edits=sync(c,db,false); }
            try (var db=open(temp,true)) { sync(c,db,true); }
            if (edits==0 && !hash(temp).equals(sha)) throw new IOException("Unexpected change in untouched MDB");
            Files.move(temp,target);
            System.out.println("Exported " + edits + " changed rows to " + target);
        } finally { Files.deleteIfExists(temp); }
    }

    private static int sync(Connection c, Database db, boolean verify) throws Exception {
        int edits=0;
        for (var m:AutosImport.TABLES) {
            Table table=db.getTable(m.source());
            if (table==null || m.editable().isEmpty()) continue;
            String sql="SELECT l.external_id,t.* FROM external_record_links l JOIN " + m.target()
                    +" t ON t."+m.id()+"=l.local_id WHERE l.external_system_id=1 AND l.external_table=?";
            Map<String,Map<String,Object>> records=new HashMap<>();
            try (var p=c.prepareStatement(sql)) {
                p.setString(1,m.source());
                try (var r=p.executeQuery()) {
                    while (r.next()) {
                        var fields=new LinkedHashMap<String,Object>();
                        for (var col:m.editable().entrySet()) fields.put(col.getValue(),r.getString(col.getKey()));
                        records.put(r.getString(1),fields);
                    }
                }
            }
            Cursor cursor=table.getDefaultCursor();
            Row row;
            while ((row=cursor.getNextRow())!=null) {
                var fields=records.remove(Objects.toString(row.get(m.key()),""));
                if (fields==null) continue;
                Row current=row;
                fields.entrySet().removeIf(e->Objects.equals(current.get(e.getKey()),e.getValue()));
                if (fields.isEmpty()) continue;
                if (verify) throw new IOException("Read-back mismatch: "+m.source()+" "+fields.keySet());
                for (String name:fields.keySet()) {
                    if (!row.containsKey(name)) throw new IOException("Missing column "+m.source()+"."+name);
                }
                cursor.updateCurrentRowFromMap(fields);
                edits++;
            }
            if (!records.isEmpty()) throw new IOException("Unmatched records: "+m.source());
        }
        return edits;
    }
}
