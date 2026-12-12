package net.errs.engine;

import java.sql.Connection;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.ap.ApService;
import net.errs.engine.ar.ArService;
import net.errs.engine.closing.DailyClosingService;
import net.errs.engine.estimate.EstimateService;
import net.errs.engine.gl.JournalPoster;
import net.errs.engine.inventory.InventoryService;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import net.errs.engine.workorder.WoCalculator.TaxPolicy;
import net.errs.engine.workorder.WorkOrderService;

/**
 * Facade over the ERRS transaction engine.
 *
 * <p>The engine is a plain Java library: it depends only on a DataSource
 * and its own config record — no Spring, no servlet, no GUI. Any frontend
 * (the existing errs-web app, a future one, CLI tools, the replay
 * harness) constructs an ErrsEngine and calls service methods; every
 * public operation is atomic (all-or-nothing) per {@link EngineDb}.
 *
 * <p>Configuration is explicit and validated at first use:
 * <ul>
 *   <li>{@code slots} — account-map slot → ledger account code (kb/08
 *       §5.4; missing slots throw Mapping, never fall back);</li>
 *   <li>{@code stockLocationId} — single default location (multi-location
 *       transfers are a later extension);</li>
 *   <li>{@code negativePolicy} — REJECT default (legacy ALLOWED negative
 *       stock unguarded; corrected);</li>
 *   <li>{@code taxPolicy} — explicit discount/tax interaction (legacy
 *       behavior unresolved, kb/08 O6).</li>
 * </ul>
 */
public final class ErrsEngine {

    /** Immutable engine configuration. */
    public record Config(long shopId,
                         Map<String, String> slots,
                         long stockLocationId,
                         NegativePolicy negativePolicy,
                         TaxPolicy taxPolicy) {
        public Config {
            if (shopId <= 0) {
                throw new ErrsException.Validation("shopId required");
            }
            if (slots == null || slots.isEmpty()) {
                throw new ErrsException.Validation("account slots required");
            }
            if (stockLocationId <= 0) {
                throw new ErrsException.Validation("stock location required");
            }
        }
    }

    private final EngineDb db;
    private final Config config;
    private final JournalPoster poster;
    private final InventoryService inventory;
    private final WorkOrderService workOrders;
    private final ArService ar;
    private final ApService ap;
    private final EstimateService estimates;
    private final DailyClosingService closing;
    private volatile AccountMap accounts;

    public ErrsEngine(DataSource dataSource, Config config) {
        this.db = new EngineDb(dataSource);
        this.config = config;
        this.poster = new JournalPoster(db, config.shopId());
        this.inventory = new InventoryService(db, config.stockLocationId(),
                config.negativePolicy());
        this.workOrders = new WorkOrderService(db, config.shopId(), null,
                poster, inventory, config.taxPolicy());
        this.ar = new ArService(db, config.shopId(), null, poster);
        this.ap = new ApService(db, config.shopId(), null, poster, inventory);
        this.estimates = new EstimateService(db, config.shopId(), workOrders);
        this.closing = new DailyClosingService(db, config.shopId());
    }

    /**
     * Account map, loaded and validated on first use inside a transaction.
     * Services receive it lazily because loading needs a Connection.
     */
    public AccountMap accounts() {
        AccountMap local = accounts;
        if (local == null) {
            local = db.inTx(conn -> AccountMap.load(conn, config.shopId(),
                    config.slots()));
            accounts = local;
            // rewire services with the now-available map
            workOrders.setAccounts(local);
            ar.setAccounts(local);
            ap.setAccounts(local);
        }
        return local;
    }

    public EngineDb db() { return db; }
    public Config config() { return config; }
    public net.errs.engine.pricing.PricingService pricing() {
        return new net.errs.engine.pricing.PricingService(db, config.shopId());
    }
    public JournalPoster journal() { return poster; }
    public InventoryService inventory() { return inventory; }
    public WorkOrderService workOrders() { return workOrders; }
    public ArService ar() { return ar; }
    public ApService ap() { return ap; }
    public EstimateService estimates() { return estimates; }
    public DailyClosingService closing() { return closing; }

    /** Run arbitrary read work inside an engine transaction. */
    public <T> T readTx(EngineDb.TxWork<T> work) {
        return db.inTx(work);
    }

    /** Void body executable inside an engine transaction. */
    @FunctionalInterface
    public interface TxBody {
        void run(Connection conn) throws java.sql.SQLException;
    }

    /** Run a void body inside an engine transaction. */
    public void runTx(TxBody body) {
        db.inTx(conn -> {
            body.run(conn);
            return null;
        });
    }
}
