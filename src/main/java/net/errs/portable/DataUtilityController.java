package net.errs.portable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.sql.DataSource;
import net.errs.common.security.DbUserDetailsService.AuthUser;
import net.errs.common.security.UserPermissions;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.internal.system.QbImportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * App-profile data utilities (system > data-utilities page): Autos2000
 * .mdb import and the owner-only fail-closed database wipe. Lives in
 * net.errs.portable because the importer (AutosExchange/AutosImport) is
 * package-private there; no profile restriction so the dev and app
 * instances serve the same page.
 *
 * <p>Every destructive operation is gated: owner only (the same
 * {@code allowedModules == null} semantics as the setup ImportController),
 * an exact typed WIPE token plus an explicit checkbox, and — for wipes —
 * a completed database backup BEFORE the first DELETE. A wipe that cannot
 * produce a backup is refused; nothing is deleted.</p>
 *
 * <p>The wipe keeps exactly the {@link ImportController#SEED_TABLES} seed
 * set (shops, stock_locations, ledger_accounts, schema_migrations,
 * shop_users, shop_user_permissions, errs_audit_events, zip_codes,
 * shop_preferences) and resets identity counters, so
 * {@link ImportController#emptyShop} is true afterwards.</p>
 */
@Controller
@RequestMapping("/system/data-utilities")
public class DataUtilityController {

    private static final Logger log =
            LoggerFactory.getLogger(DataUtilityController.class);

    /** The only accepted confirmation token for any destructive action. */
    static final String WIPE_TOKEN = "WIPE";

    private final DataSource ds;
    private final UserPermissions permissions;
    private final net.errs.common.web.ShopContext shop;
    private final String jdbcUrl;
    private final String jdbcUser;
    private final String jdbcPassword;
    private final Path backupsDir;

    @org.springframework.beans.factory.annotation.Autowired
    public DataUtilityController(
            DataSource ds, UserPermissions permissions,
            net.errs.common.web.ShopContext shop,
            @Value("${spring.datasource.url:}") String jdbcUrl,
            @Value("${spring.datasource.username:}") String jdbcUser,
            @Value("${spring.datasource.password:}") String jdbcPassword) {
        this(ds, permissions, shop, jdbcUrl, jdbcUser, jdbcPassword,
                Path.of("backups"));
    }

    DataUtilityController(
            DataSource ds, UserPermissions permissions,
            net.errs.common.web.ShopContext shop,
            String jdbcUrl, String jdbcUser, String jdbcPassword,
            Path backupsDir) {
        this.ds = ds;
        this.permissions = permissions;
        this.shop = shop;
        this.jdbcUrl = jdbcUrl;
        this.jdbcUser = jdbcUser;
        this.jdbcPassword = jdbcPassword;
        this.backupsDir = backupsDir;
    }

    /** Outcome of one wipe: the backup that guarded it, the business
     *  tables emptied, and any identity-counter resets that failed
     *  (reported, never silent — the rows themselves are gone). */
    record WipeResult(String backup, List<String> tables,
                      List<String> countersFailed) {}

    // ---- owner gate -------------------------------------------------

    /** Same semantics as the setup ImportController check: only an
     *  explicit owner (allowedModules == null) may run these. */
    private long requireOwner(AuthUser user) {
        if (user == null || permissions.allowedModules(user.userId()) != null)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Owner access required");
        return user.userId();
    }

    private static void requireWipeConfirmation(String confirmWipe,
                                                String confirmToken) {
        if (confirmWipe == null)
            throw new ErrsException.Validation(
                    "Tick the confirmation box before wiping.");
        if (!WIPE_TOKEN.equals(confirmToken))
            throw new ErrsException.Validation(
                    "Type WIPE exactly to confirm. Nothing was deleted.");
    }

    // ---- import -----------------------------------------------------

    /** Plain import: empty shop only. A populated shop is refused
     *  before anything is written; the owner may use Wipe & Import. */
    @PostMapping("/import")
    public synchronized String importDatabase(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam("database") MultipartFile file,
            @RequestParam(required = false) String customerNames)
            throws Exception {
        long userId = requireOwner(user);
        String names = customerNamesOrThrow(customerNames);
        Path snapshot = storeUpload(file);
        try (Connection c = ds.getConnection()) {
            requireImportSupport(c);
            if (!ImportController.emptyShop(c))
                throw new ErrsException.State(
                        "This shop already contains records. Import requires"
                        + " an empty shop — use Wipe & Import to replace the"
                        + " existing data. Nothing was changed.");
            MigrationRunner.run(c, shop.shopId());
            AutosExchange.importSnapshot(c, snapshot, names, shop.shopId());
            auditImport(userId, "import");
        } finally {
            Files.deleteIfExists(snapshot);
        }
        return "redirect:/system/data-utilities?tab=import&imported=1";
    }

    /** Owner-only wipe-then-import: support check, backup, wipe, all
     *  before the first byte of the import runs. */
    @PostMapping("/wipe-import")
    public synchronized String wipeImport(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam("database") MultipartFile file,
            @RequestParam(required = false) String customerNames,
            @RequestParam(name = "confirmWipe", required = false)
                    String confirmWipe,
            @RequestParam(name = "confirmToken", required = false)
                    String confirmToken) throws Exception {
        long userId = requireOwner(user);
        String names = customerNamesOrThrow(customerNames);
        requireWipeConfirmation(confirmWipe, confirmToken);
        Path snapshot = storeUpload(file);
        WipeResult wiped;
        try {
            // Import support must be proven BEFORE the wipe runs: a
            // deployment that cannot import must not lose its data.
            try (Connection c = ds.getConnection()) {
                requireImportSupport(c);
            }
            wiped = wipe(userId);
            try (Connection c = ds.getConnection()) {
                MigrationRunner.run(c, shop.shopId());
                AutosExchange.importSnapshot(c, snapshot, names,
                        shop.shopId());
                auditImport(userId, "wipe-import");
            }
        } finally {
            Files.deleteIfExists(snapshot);
        }
        return "redirect:/system/data-utilities?tab=import&imported=1&wiped=1"
                + redirectTail(wiped);
    }

    private String customerNamesOrThrow(String customerNames) {
        String names = customerNames == null ? "company" : customerNames;
        if (!names.equals("company") && !names.equals("person"))
            throw new ErrsException.Validation(
                    "Customer names must be company or person.");
        return names;
    }

    /** Same validation as the setup ImportController: nonempty file
     *  with an .mdb suffix, staged outside the request scope. */
    private static Path storeUpload(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty() || file.getOriginalFilename() == null
                || !file.getOriginalFilename()
                        .toLowerCase(Locale.ROOT).endsWith(".mdb"))
            throw new ErrsException.Validation("Choose a nonempty .mdb file.");
        Path snapshot = Files.createTempFile("errs-datautil-", ".mdb");
        file.transferTo(snapshot);
        return snapshot;
    }

    /** The importer writes mdb_source/mdb_baseline/mdb_work_totals and
     *  requires the external_systems ledger; deployments without those
     *  tables (errs_db_2 predates the portable baseline) refuse BEFORE
     *  any destructive statement runs. */
    private static void requireImportSupport(Connection c)
            throws SQLException {
        for (String table : List.of("mdb_source", "mdb_baseline",
                "mdb_work_totals")) {
            boolean present;
            try (var ps = c.prepareStatement(
                    "SELECT 1 FROM " + table + " LIMIT 1")) {
                ps.executeQuery().close();
                present = true;
            } catch (SQLException e) {
                present = false;
            }
            if (!present)
                throw new ErrsException.State(
                        "This deployment lacks the Autos2000 import table "
                        + table + "; database import is unavailable here."
                        + " Nothing was changed.");
        }
    }

    private void auditImport(long userId, String action) throws SQLException {
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(), userId,
                "POST", "/system/data-utilities/" + action));
        try (Connection c = ds.getConnection()) {
            EngineAudit.detail(c, "DB_IMPORT", "shop/" + shop.shopId(),
                    "endpoint=" + action, "import committed");
        }
    }

    // ---- QuickBooks IIF import (frmImportFromQB parity) --------------

    /** Owner-only QuickBooks .iif import (kb/15 frmImportFromQB): the
     *  mirror of the frmQBExport surface. Every parsed transaction
     *  lands in the engine journal through {@link QbImportService}
     *  (double-entry, shop-scoped, atomic, audited). A malformed,
     *  imbalanced, label-unresolvable or duplicate file is refused
     *  with nothing written — the whole run is one transaction. */
    @PostMapping("/qb-import")
    public synchronized String importQbIif(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam("iifFile") MultipartFile file) throws Exception {
        long userId = requireOwner(user);
        byte[] bytes = readQbUpload(file);
        String fileName = baseName(file.getOriginalFilename());
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(), userId,
                "POST", "/system/data-utilities/qb-import"));
        QbImportService.ImportOutcome out =
                new QbImportService(ds, shop).importIif(bytes, fileName,
                        userId);
        return "redirect:/system/data-utilities?tab=qb-import&qbimport=1"
                + "&transactions=" + out.transactions()
                + "&dedup=" + out.dedupMode();
    }

    /** Upload validation mirroring {@link #storeUpload}: nonempty
     *  file with an .iif suffix. The bytes stay in memory — the
     *  parser consumes the whole file and nothing touches disk. */
    private static byte[] readQbUpload(MultipartFile file) {
        if (file == null || file.isEmpty()
                || file.getOriginalFilename() == null
                || !file.getOriginalFilename()
                        .toLowerCase(Locale.ROOT).endsWith(".iif"))
            throw new ErrsException.Validation(
                    "Choose a nonempty QuickBooks .iif file.");
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ErrsException.Invariant(
                    "could not read the .iif upload", e);
        }
    }

    /** Basename for the audit row: no path component ever reaches
     *  the audit trail or the redirect. */
    private static String baseName(String name) {
        String n = name == null ? "" : name;
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        return slash >= 0 ? n.substring(slash + 1) : n;
    }

    // ---- wipe -------------------------------------------------------

    /** Standalone owner-only wipe. Backup first, fail closed. */
    @PostMapping("/wipe")
    public synchronized String wipeDatabase(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam(name = "confirmWipe", required = false)
                    String confirmWipe,
            @RequestParam(name = "confirmToken", required = false)
                    String confirmToken) throws Exception {
        long userId = requireOwner(user);
        requireWipeConfirmation(confirmWipe, confirmToken);
        WipeResult result = wipe(userId);
        return "redirect:/system/data-utilities?tab=wipe&wiped=1"
                + redirectTail(result);
    }

    /** Backup, then delete every business row in one transaction with
     *  the audit row, then reset identity counters. Refuses (before any
     *  DELETE) when no backup can be produced. */
    private WipeResult wipe(long userId) throws Exception {
        try (Connection c = ds.getConnection()) {
            String backup = backupDatabase(c);
            List<String> tables = businessTables(c);
            boolean h2 = isH2(c);
            EngineAudit.bind(new EngineAudit.Actor(shop.shopId(), userId,
                    "POST", "/system/data-utilities/wipe"));
            inTxFkOff(h2, conn -> {
                for (String table : tables)
                    EngineDb.exec(conn, "DELETE FROM " + table);
                EngineAudit.detail(conn, "DB_WIPE",
                        "shop/" + shop.shopId(),
                        "business tables=" + tables.size(),
                        "backup=" + backup
                        + "; wiped=" + String.join(",", tables));
                return null;
            });
            List<String> failed = new ArrayList<>();
            try (Connection counters = ds.getConnection()) {
                for (String table : tables) {
                    try {
                        resetIdentityCounter(counters, table, h2);
                    } catch (SQLException e) {
                        failed.add(table);
                        log.warn("identity counter reset failed for {}",
                                table, e);
                    }
                }
            }
            return new WipeResult(backup, tables, failed);
        }
    }

    /** Every BASE TABLE of the served database except the seed set.
     *  Names are validated before they ever reach a statement. */
    private static List<String> businessTables(Connection c)
            throws SQLException {
        List<String> out = new ArrayList<>();
        try (var ps = c.prepareStatement("SELECT table_name FROM"
                + " information_schema.tables WHERE table_schema=?"
                + " AND table_type='BASE TABLE' ORDER BY table_name")) {
            ps.setString(1, ImportController.currentSchema(c));
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (ImportController.SEED_TABLES.contains(name)) continue;
                    if (!name.matches("[a-z0-9_]+"))
                        throw new ErrsException.Invariant(
                                "Unexpected table name in wipe scope: "
                                + name);
                    out.add(name);
                }
            }
        }
        return out;
    }

    private static boolean isH2(Connection c) throws SQLException {
        return c.getMetaData().getDatabaseProductName().startsWith("H2");
    }

    /** One atomic referential-integrity-free unit of work. The
     *  toggle-back runs on the SUCCESS path only: H2 implicitly
     *  commits pending work on SET commands, so a toggle in a
     *  finally block would commit a failed transaction's deletes
     *  (probe-verified). A failed run repairs the setting from a
     *  fresh connection — a no-op when the setting is
     *  session-scoped (MySQL FOREIGN_KEY_CHECKS). */
    private <T> T inTxFkOff(boolean h2, EngineDb.TxWork<T> work) {
        try {
            return new EngineDb(ds).inTx(conn -> {
                toggleReferentialIntegrity(conn, h2, true);
                T out = work.run(conn);
                toggleReferentialIntegrity(conn, h2, false);
                return out;
            });
        } catch (RuntimeException e) {
            try (Connection fix = ds.getConnection()) {
                toggleReferentialIntegrity(fix, h2, false);
            } catch (SQLException repair) {
                log.warn("referential integrity repair failed", repair);
            }
            throw e;
        }
    }

    private static void toggleReferentialIntegrity(Connection c, boolean h2,
                                                   boolean off)
            throws SQLException {
        try (var s = c.createStatement()) {
            s.execute(h2
                    ? (off ? "SET REFERENTIAL_INTEGRITY FALSE"
                           : "SET REFERENTIAL_INTEGRITY TRUE")
                    : (off ? "SET FOREIGN_KEY_CHECKS=0"
                           : "SET FOREIGN_KEY_CHECKS=1"));
        }
    }

    /** H2 needs the identity column name for RESTART; MySQL resets the
     *  table-level counter. Both are validated against the identifier
     *  rule before interpolation. */
    private static void resetIdentityCounter(Connection c, String table,
                                             boolean h2) throws SQLException {
        if (!table.matches("[a-z0-9_]+"))
            throw new SQLException("Unexpected table name: " + table);
        if (!h2) {
            try (var s = c.createStatement()) {
                s.execute("ALTER TABLE " + table + " AUTO_INCREMENT = 1");
            }
            return;
        }
        String column = identityColumn(c, table, h2);
        if (column == null) return;
        try (var s = c.createStatement()) {
            s.execute("ALTER TABLE " + table + " ALTER COLUMN " + column
                    + " RESTART WITH 1");
        }
    }

    private static String identityColumn(Connection c, String table,
                                         boolean h2) throws SQLException {
        String catalog = h2 ? null : c.getCatalog();
        String schema = h2 ? c.getSchema() : null;
        try (var rs = c.getMetaData().getColumns(catalog, schema, table,
                null)) {
            while (rs.next()) {
                if ("YES".equalsIgnoreCase(rs.getString("IS_AUTOINCREMENT"))) {
                    String column = rs.getString("COLUMN_NAME");
                    if (column != null && column.matches("[A-Za-z0-9_]+"))
                        return column;
                }
            }
        }
        return null;
    }

    // ---- restore (fail closed, backup first) ------------------------

    /** Owner-only restore from a downloaded H2 snapshot (legacy
     *  frmRevBkp / frmUpdateData / frmImportArchive parity, kb/15).
     *  Same gating as the wipe: owner, checkbox + exact WIPE token,
     *  and a completed fresh backup BEFORE the first DELETE. Data-only
     *  replay: the deployed schema (owned by migrations) and the seed
     *  set (shop identity, users, permissions, audit, migrations
     *  ledger, zip codes, preferences, disposable marker) are kept,
     *  so the restore never regresses accounts or the migration
     *  ledger. A non-H2 (shared server) database refuses: restore is
     *  a portable single-shop operation. Any failure rolls the whole
     *  replay back — nothing is half-restored. */
    @PostMapping("/restore")
    public synchronized String restoreDatabase(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam("snapshot") MultipartFile file,
            @RequestParam(name = "confirmWipe", required = false)
                    String confirmWipe,
            @RequestParam(name = "confirmToken", required = false)
                    String confirmToken) throws Exception {
        long userId = requireOwner(user);
        requireWipeConfirmation(confirmWipe, confirmToken);
        Path staged = storeSnapshot(file);
        String backup;
        int restored;
        try {
            try (Connection c = ds.getConnection()) {
                if (!isH2(c)) {
                    throw new ErrsException.State(
                            "Restore is available on the portable"
                            + " single-shop database only; server-side"
                            + " restores are an infrastructure operation."
                            + " Nothing was changed.");
                }
                // Backup first: the restore replaces business data, so
                // the pre-restore state must be recoverable.
                backup = backupDatabase(c);
                restored = restoreFrom(c, staged);
            }
        } finally {
            Files.deleteIfExists(staged);
        }
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(), userId,
                "POST", "/system/data-utilities/restore"));
        try (Connection c = ds.getConnection()) {
            EngineAudit.detail(c, "DB_RESTORE", "shop/" + shop.shopId(),
                    "endpoint=restore",
                    "snapshot inserts=" + restored + "; backup=" + backup);
        }
        return "redirect:/system/data-utilities?tab=restore&restored=1"
                + "&backup=" + java.net.URLEncoder.encode(
                        backup, StandardCharsets.UTF_8);
    }

    /** Replays the snapshot's business rows in ONE transaction: clear
     *  the business tables, then run every INSERT of the script for a
     *  non-seed table. Seed-table statements and all DDL are skipped
     *  (schema and identity stay deployed-owned). Statement splitting
     *  tracks H2 script comments (';' comment lines) and string
     *  literals (incl. '' escapes and embedded newlines). */
    private int restoreFrom(Connection c, Path script) throws Exception {
        List<String> statements = splitStatements(
                Files.readString(script, StandardCharsets.UTF_8));
        boolean h2 = isH2(c);
        int[] inserted = {0};
        inTxFkOff(h2, conn -> {
            for (String table : businessTables(conn))
                EngineDb.exec(conn, "DELETE FROM " + table);
            for (String stmt : statements) {
                if (!stmt.regionMatches(true, 0, "INSERT INTO",
                        0, "INSERT INTO".length()))
                    continue;
                String table = insertTarget(stmt);
                if (table == null
                        || ImportController.SEED_TABLES.contains(table))
                    continue;
                EngineDb.exec(conn, stmt);
                inserted[0]++;
            }
            return null;
        });
        return inserted[0];
    }

    /** Splits an H2 SCRIPT dump into statements. H2 writes each
     *  statement terminated by ';'; comment lines start with ';'.
     *  Single-quoted strings (with '' escapes, newlines included)
     *  are tracked so ';' inside a value never splits. */
    static List<String> splitStatements(String script) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inString = false;
        boolean atLineStart = true;
        for (int i = 0; i < script.length(); i++) {
            char ch = script.charAt(i);
            if (ch == '\n') {
                atLineStart = true;
                cur.append(ch);
                continue;
            }
            if (ch == ' ' || ch == '\t' || ch == '\r') {
                cur.append(ch);
                continue;
            }
            if (atLineStart && !inString) {
                atLineStart = false;
                if (ch == ';'
                        || (ch == '-' && i + 1 < script.length()
                                && script.charAt(i + 1) == '-')) {
                    // H2 comment line ('; ...' or '-- ...'): skip it.
                    int nl = script.indexOf('\n', i);
                    i = nl < 0 ? script.length() : nl;
                    continue;
                }
            }
            if (ch == '\'') {
                if (inString && i + 1 < script.length()
                        && script.charAt(i + 1) == '\'') {
                    cur.append("''");
                    i++;
                    continue;
                }
                inString = !inString;
            }
            cur.append(ch);
            if (!inString && ch == ';') {
                String stmt = cur.toString().trim();
                if (stmt.endsWith(";"))
                    stmt = stmt.substring(0, stmt.length() - 1).trim();
                if (!stmt.isEmpty()) out.add(stmt);
                cur.setLength(0);
                atLineStart = true;
            }
        }
        String tail = cur.toString().trim();
        if (tail.endsWith(";"))
            tail = tail.substring(0, tail.length() - 1).trim();
        if (!tail.isEmpty()) out.add(tail);
        return out;
    }

    /** Table name of an INSERT statement (schema-qualified names are
     *  reduced to the bare identifier, validated). null when the
     *  target is not a plain identifier. */
    static String insertTarget(String stmt) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)^INSERT\\s+INTO\\s+([A-Za-z0-9_\".]+)")
                .matcher(stmt);
        if (!m.find()) return null;
        String name = m.group(1);
        int dot = name.lastIndexOf('.');
        if (dot >= 0) name = name.substring(dot + 1);
        name = name.replace("\"", "").replace("`", "").toLowerCase(
                Locale.ROOT);
        return name.matches("[a-z0-9_]+") ? name : null;
    }

    /** Snapshot upload: nonempty file with a .sql suffix (the exact
     *  artefact the backup download streams). */
    private static Path storeSnapshot(MultipartFile file)
            throws IOException {
        if (file == null || file.isEmpty()
                || file.getOriginalFilename() == null
                || !file.getOriginalFilename().toLowerCase(Locale.ROOT)
                        .endsWith(".sql"))
            throw new ErrsException.Validation(
                    "Choose the nonempty .sql snapshot produced by the"
                    + " backup download.");
        Path staged = Files.createTempFile("errs-restore-", ".sql");
        file.transferTo(staged);
        return staged;
    }

    // ---- backup (fail closed) ---------------------------------------

    /** Owner-only database backup download — legacy frmBackUp /
     *  frmBackupPopup parity (kb/15). The portable single-shop H2
     *  database is snapshotted through the same fail-closed code
     *  path that guards the wipe and handed to the owner. A shared
     *  server database REFUSES before producing anything: a dump of
     *  the multi-tenant server would export other shops' data, and
     *  server-side backup/restore is an infrastructure operation. */
    @GetMapping("/backup")
    public synchronized ResponseEntity<Resource> downloadBackup(
            @AuthenticationPrincipal AuthUser user) throws Exception {
        long userId = requireOwner(user);
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(), userId,
                "GET", "/system/data-utilities/backup"));
        String backup;
        try (Connection c = ds.getConnection()) {
            if (!isH2(c)) {
                throw new ErrsException.State(
                        "Backup download is available on the portable"
                        + " single-shop database only; server-side"
                        + " backups are an infrastructure operation.");
            }
            backup = backupDatabase(c);
            EngineAudit.detail(c, "BACKUP_DOWNLOAD",
                    "shop/" + shop.shopId(), null, "backup=" + backup);
        }
        Path out = Path.of(backup);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(out.getFileName().toString(),
                                        StandardCharsets.UTF_8)
                                .build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(Files.size(out))
                .body(new FileSystemResource(out));
    }

    /** Produces the pre-wipe backup or throws — the caller never
     *  reaches a DELETE without a completed, non-empty snapshot. */
    private String backupDatabase(Connection c) throws Exception {
        Files.createDirectories(backupsDir);
        String stamp = java.time.format
                .DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                .format(java.time.LocalDateTime.now());
        if (isH2(c)) {
            Path out = backupsDir.resolve("errs-h2-" + stamp + "-"
                    + java.util.UUID.randomUUID() + ".sql");
            try (var s = c.createStatement()) {
                s.execute("SCRIPT TO '"
                        + out.toString().replace("'", "''") + "'");
            }
            if (Files.size(out) == 0) {
                Files.deleteIfExists(out);
                throw new ErrsException.State(
                        "Database backup produced an empty snapshot;"
                        + " wipe refused.");
            }
            return out.toAbsolutePath().toString();
        }
        String product = c.getMetaData().getDatabaseProductName();
        if (!product.startsWith("MySQL") && !product.startsWith("MariaDB"))
            throw new ErrsException.State("Unsupported database " + product
                    + "; backup-first wipe refused.");
        String binary = findMysqldump();
        if (binary == null)
            throw new ErrsException.State(
                    "mysqldump not found on this host; backup-first wipe"
                    + " refused.");
        String rest = jdbcUrl.substring(jdbcUrl.indexOf("//") + 2);
        int query = rest.indexOf('?');
        if (query >= 0) rest = rest.substring(0, query);
        int slash = rest.indexOf('/');
        if (slash < 0 || slash == rest.length() - 1)
            throw new ErrsException.State(
                    "Cannot parse the datasource URL for mysqldump;"
                    + " wipe refused.");
        String hostPort = rest.substring(0, slash);
        String database = rest.substring(slash + 1);
        if (!database.matches("[A-Za-z0-9_]+"))
            throw new ErrsException.State(
                    "Cannot parse the database name for mysqldump;"
                    + " wipe refused.");
        String host = hostPort;
        String port = "3306";
        int colon = hostPort.indexOf(':');
        if (colon >= 0) {
            host = hostPort.substring(0, colon);
            port = hostPort.substring(colon + 1);
        }
        Path out = backupsDir.resolve(database + "-" + stamp + ".sql");
        // Credentials travel in a 0600 option file passed via
        // --defaults-file: the password never appears on the command line
        // (ps-visible), and --defaults-file isolates the dump from a
        // stray ~/.my.cnf — which on some hosts points at unrelated
        // servers and whose password otherwise overrides everything —
        // and from the client's unreliable MYSQL_PWD handling. Values
        // are UNQUOTED: MariaDB's option-file parser sends quoted
        // passwords verbatim, quotes included (verified on 13.1.2).
        if (!dumpSafeValue(jdbcUser) || !dumpSafeValue(jdbcPassword))
            throw new ErrsException.State(
                    "Database credentials contain characters that cannot"
                    + " be represented for the dump backup; wipe refused.");
        Path credFile = Files.createTempFile(backupsDir, "errs-dump-",
                ".cnf");
        try {
            try {
                Files.setPosixFilePermissions(credFile,
                        java.nio.file.attribute.PosixFilePermissions
                                .fromString("rw-------"));
            } catch (UnsupportedOperationException | IOException ignored) {
                // Windows: fall back to the temp directory's ACLs
            }
            Files.writeString(credFile,
                    "[client]\nuser=" + jdbcUser + "\npassword="
                            + (jdbcPassword == null ? "" : jdbcPassword)
                            + "\n",
                    StandardCharsets.UTF_8);
            ProcessBuilder pb = new ProcessBuilder(binary,
                    "--defaults-file=" + credFile,
                    "--single-transaction", "-h", host, "-P", port,
                    database);
            pb.redirectOutput(out.toFile());
            Path errFile = backupsDir.resolve(database + "-" + stamp
                    + ".err");
            pb.redirectError(errFile.toFile());
            int rc;
            try {
                rc = pb.start().waitFor();
            } catch (IOException e) {
                throw new ErrsException.State(
                        "mysqldump could not run; backup-first wipe refused.");
            }
            String err = Files.exists(errFile)
                    ? Files.readString(errFile, StandardCharsets.UTF_8) : "";
            Files.deleteIfExists(errFile);
            if (rc != 0 || Files.size(out) == 0) {
                Files.deleteIfExists(out);
                throw new ErrsException.State("mysqldump failed (exit " + rc
                        + "); backup-first wipe refused. "
                        + err.substring(0, Math.min(err.length(), 300)));
            }
            return out.toAbsolutePath().toString();
        } finally {
            Files.deleteIfExists(credFile);
        }
    }

    /** Dump credentials must be representable as unquoted option-file
     *  values: no comment characters (# ;), no control characters, no
     *  leading/trailing whitespace (the parser trims those). */
    private static boolean dumpSafeValue(String s) {
        return s != null && s.matches("[^#;\\x00-\\x1F\\x7F]*")
                && s.equals(s.strip());
    }

    private static String findMysqldump() {
        // mariadb-dump first: distributions that alias mysqldump to it
        // print a deprecation warning otherwise, and some ship only the
        // mariadb- prefixed name.
        for (String candidate : List.of("mariadb-dump", "mysqldump",
                "/usr/sbin/mariadb-dump", "/usr/sbin/mysqldump",
                "/usr/bin/mariadb-dump", "/usr/bin/mysqldump",
                "/usr/local/bin/mariadb-dump",
                "/usr/local/bin/mysqldump")) {
            Path path = Path.of(candidate);
            if (candidate.indexOf('/') >= 0
                    ? Files.isExecutable(path)
                    : onPath(candidate))
                return candidate;
        }
        return null;
    }

    private static boolean onPath(String name) {
        String path = System.getenv("PATH");
        if (path == null) return false;
        for (String dir : path.split(java.io.File.pathSeparator)) {
            if (Files.isExecutable(Path.of(dir, name))) return true;
        }
        return false;
    }

    private String redirectTail(WipeResult result) {
        String tail = "&backup=" + java.net.URLEncoder.encode(
                result.backup(), StandardCharsets.UTF_8);
        if (!result.countersFailed().isEmpty()) tail += "&counters=warn";
        return tail;
    }
}