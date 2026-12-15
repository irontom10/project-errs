package net.errs.portable;

import jakarta.servlet.http.HttpSession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Set;
import javax.sql.DataSource;
import net.errs.common.security.DbUserDetailsService.AuthUser;
import net.errs.common.security.UserPermissions;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Controller
@Profile("portable & !dev & !server & !remote")
@RequestMapping("/setup/import")
public class ImportController {
    public static final String PENDING = "errs.setup.import";
    private static final String PAGE = "internal/pages/system/import";
    private final DataSource ds;
    private final UserPermissions permissions;

    public ImportController(DataSource ds, UserPermissions permissions) {
        this.ds = ds;
        this.permissions = permissions;
    }

    private void check(HttpSession session, AuthUser owner) {
        if (owner == null || !Boolean.TRUE.equals(session.getAttribute(PENDING))
                || permissions.allowedModules(owner.userId()) != null)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "First owner setup required");
    }

    @GetMapping
    public String page(HttpSession session, @AuthenticationPrincipal AuthUser owner) {
        check(session, owner);
        return PAGE;
    }

    @PostMapping("/skip")
    public synchronized String skip(HttpSession session, @AuthenticationPrincipal AuthUser owner) {
        check(session, owner);
        session.removeAttribute(PENDING);
        return "redirect:/";
    }

    @PostMapping
    public synchronized String upload(HttpSession session, @AuthenticationPrincipal AuthUser owner,
                                      @RequestParam("database") MultipartFile file,
                                      @RequestParam(required = false) String customerNames,
                                      Model model) throws Exception {
        check(session, owner);
        if (customerNames == null) customerNames = "company";
        if (!customerNames.equals("company") && !customerNames.equals("person")) {
            model.addAttribute("problem",
                    "Customer names must be company or person.");
            return PAGE;
        }
        if (file.isEmpty() || file.getOriginalFilename() == null
                || !file.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".mdb")) {
            model.addAttribute("problem", "Choose a nonempty .mdb file.");
            return PAGE;
        }
        Path snapshot = Files.createTempFile("errs-setup-", ".mdb");
        try {
            file.transferTo(snapshot);
            try (var c = ds.getConnection()) {
                if (!emptyShop(c)) {
                    model.addAttribute("problem", "This shop already contains records. Import requires an empty shop.");
                    return PAGE;
                }
                AutosExchange.importSnapshot(c, snapshot, customerNames);
            }
        } catch (Exception e) {
            model.addAttribute("problem", "Import failed. Check that this is a complete, closed Autos2000 data MDB. You can retry or skip.");
            return PAGE;
        } finally {
            Files.deleteIfExists(snapshot);
        }
        session.removeAttribute(PENDING);
        return "redirect:/?imported=true";
    }

    // No merging existing business data or accepting a second snapshot.

    /** Tables the importer treats as non-business: startup-seeded reference
     *  and configuration data (baseline seed + MigrationRunner seed +
     *  import choice), not business records. They must not block the
     *  import, and the data-utilities wipe keeps exactly this set. */
    static final Set<String> SEED_TABLES = Set.of(
            "shops", "stock_locations", "ledger_accounts", "schema_migrations",
            "shop_users", "shop_user_permissions", "errs_audit_events",
            "zip_codes", "shop_preferences",
            // Test-infrastructure marker (DEPLOYMENT.md): proves the
            // served database is the disposable local errs_db_2. Not
            // business data — a wipe must keep the row, or the test
            // harness fails closed and emptyShop() sees a "populated"
            // shop forever after.
            "errs_test_environment");

    /** The information_schema schema/catalog holding the served database.
     *  H2 namespaces by schema ('public'); MySQL/MariaDB namespaces by
     *  catalog (the database name, e.g. errs_db_2). A hardcoded 'public'
     *  would silently see zero tables on MySQL and report a populated
     *  shop as empty. */
    static String currentSchema(Connection c) throws SQLException {
        String product = c.getMetaData().getDatabaseProductName();
        return product.startsWith("H2") ? c.getSchema() : c.getCatalog();
    }

    static boolean emptyShop(Connection c) throws SQLException {
        // zip_codes/shop_preferences hold startup-seeded reference and
        // configuration data (MigrationRunner seed + import choice), not
        // business records — they must not block the import.
        try (var p=c.prepareStatement("SELECT table_name FROM information_schema.tables "
                     + "WHERE table_schema=? AND table_type='BASE TABLE'");
             var probe=c.createStatement()) {
            p.setString(1,currentSchema(c));
            try (var tables=p.executeQuery()) {
                while (tables.next()) {
                    String name=tables.getString(1);
                    if (SEED_TABLES.contains(name)) continue;
                    if (!name.matches("[a-z0-9_]+")) return false;
                    try (var rows=probe.executeQuery("SELECT 1 FROM "+name+" LIMIT 1")) {
                        if (rows.next()) return false;
                    }
                }
            }
        }
        return true;
    }
}
