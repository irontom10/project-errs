package net.errs.engine;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import net.errs.engine.workorder.WoCalculator.TaxPolicy;
import net.errs.common.web.ShopContext;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Builds the single validated {@link ErrsEngine} instance for the
 * running shop. All financial mutations in the application pass through
 * this engine (no second accounting implementation anywhere).
 */
@Component
public class EngineHolder {

    /** slot name -> default legacy account code (compat-matrix 1.6). */
    private static final String[][] SLOT_DEFAULTS = {
        {AccountMap.CHECKING, "1000"},
        {AccountMap.ACCOUNTS_RECEIVABLE, "1040"},
        {AccountMap.ACCOUNTS_PAYABLE, "1060"},
        {AccountMap.INVENTORY_ASSET, "1200"},
        {AccountMap.SALES_TAX, "2030"},
        {AccountMap.WO_TOTAL, "3010"},
        {AccountMap.LABOR_REVENUE, "3020"},
        {AccountMap.PARTS_REVENUE, "3060"},
        {AccountMap.PARTS_COG, "5010"},
        {AccountMap.SUBLET_REVENUE, "3070"},
        {AccountMap.SHOP_SUPPLIES, "3080"},
        {AccountMap.DISCOUNTS, "3090"},
        {"apExpense", "5000"},
    };

    /** The canonical slot set with default codes, in declaration
     *  order (legacy tblMCIAcct combo order is documented in
     *  PARITY-ACCOUNTING.md). */
    public static Map<String, String> slotDefaults() {
        Map<String, String> out = new LinkedHashMap<>();
        for (String[] def : SLOT_DEFAULTS) {
            out.put(def[0], def[1]);
        }
        return out;
    }

    /** shop_preferences key prefix for per-shop slot overrides. */
    public static String slotPrefKey(String slot) {
        return "accountSlot." + slot;
    }

    private final DataSource dataSource;
    private final ShopContext shop;
    private final Environment env;
    private final NegativePolicy negativePolicy;
    private final TaxPolicy taxPolicy;
    private volatile ErrsEngine engine;

    public EngineHolder(DataSource dataSource, ShopContext shop,
                        Environment env,
                        @Value("${errs.inventory.negative-policy:REJECT}")
                        String negativePolicy,
                        @Value("${errs.tax.policy:ON_GROSS}")
                        String taxPolicy) {
        this.dataSource = dataSource;
        this.shop = shop;
        this.env = env;
        this.negativePolicy = NegativePolicy.valueOf(negativePolicy);
        this.taxPolicy = TaxPolicy.valueOf(taxPolicy);
    }

    public ErrsEngine engine() {
        ErrsEngine local = engine;
        if (local == null) {
            synchronized (this) {
                if (engine == null) {
                    // fail closed at first use: missing/inactive account
                    // slots surface as Mapping before any mutation
                    // (compat-matrix 1.6). Publish the engine ONLY once
                    // its account map loaded — assigning first would
                    // leave a half-initialized singleton behind (null
                    // account map wired into every service) after a
                    // failed attempt, turning the next failure into an
                    // NPE instead of the typed error.
                    ErrsEngine candidate = new ErrsEngine(dataSource, config());
                    candidate.accounts();
                    engine = candidate;
                }
                local = engine;
            }
        }
        return local;
    }

    public void invalidate() {
        // Drop the cached engine so the next engine() rebuilds with the
        // current shop_preferences slot overrides. A thread already
        // holding the old engine keeps it briefly (documented eventual
        // consistency); no mutation reads slots mid-request otherwise.
        synchronized (this) {
            engine = null;
        }
    }

    private ErrsEngine.Config config() {
        Map<String, String> slots = slotDefaults();
        for (String slot : slots.keySet()) {
            String configured = env.getProperty(
                    "errs.account-slots." + slot, (String) null);
            if (configured != null && !configured.isBlank()) {
                slots.put(slot, configured.trim());
            }
        }
        // Shop-scoped overrides (legacy tblMCIAcct was one company-wide
        // row; ERRS is multi-shop, so the setup page persists per-shop
        // codes in shop_preferences) win over the environment defaults.
        // A missing shop_preferences table (preferences not installed)
        // leaves the defaults in force.
        try (Connection c = dataSource.getConnection()) {
            for (String slot : slots.keySet()) {
                String pref = EngineDb.querySingle(c,
                        "SELECT pref_value FROM shop_preferences"
                        + " WHERE shop_id = ? AND pref_key = ?",
                        rs -> rs.getString(1), shop.shopId(),
                        slotPrefKey(slot));
                if (pref != null && !pref.isBlank()) {
                    slots.put(slot, pref.trim());
                }
            }
        } catch (SQLException e) {
            // e.g. shop_preferences absent — defaults remain.
        }
        // querySingle yields null when the shop has NO location row —
        // check before unboxing, or the missing-row case surfaces as a
        // bare NPE instead of the configured, actionable message.
        Long locationId;
        try (Connection c = dataSource.getConnection()) {
            locationId = EngineDb.querySingle(c,
                    "SELECT stock_location_id FROM stock_locations"
                    + " WHERE shop_id = ? ORDER BY stock_location_id LIMIT 1",
                    rs -> rs.getLong(1), shop.shopId());
        } catch (SQLException e) {
            throw new IllegalStateException("stock location lookup failed", e);
        }
        if (locationId == null || locationId == 0) {
            throw new IllegalStateException("no stock_locations row for shop "
                    + shop.shopId() + "; run the import/seed procedure");
        }
        return new ErrsEngine.Config(shop.shopId(), slots, locationId,
                negativePolicy, taxPolicy);
    }
}