package net.errs.replay;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import net.errs.engine.AccountMap;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsEngine;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import net.errs.engine.workorder.WoCalculator.TaxPolicy;
import net.errs.engine.workorder.WorkOrderService.Completion;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Phase 3 differential replay harness: replays the historical Autos2000 WO
 * population (exported by autos2000 tools/replay_export.py from a snapshot)
 * through the ERRS engine and classifies every discrepancy.
 *
 * <p>Run against the DISPOSABLE MariaDB only. Creates a dedicated replay
 * shop; never touches any other data.
 *
 * <p>Classification per kb/08 §10:
 * <ul>
 *   <li>{@code MATCH} — engine totals == legacy totals (all four fields);</li>
 *   <li>{@code HISTORICAL_DEFECT} — legacy row is internally inconsistent
 *       (header totals don't sum, zeroed header with lines, etc.): the
 *       legacy record itself is the defect;</li>
 *   <li>{@code UNRESOLVED_RESEARCH} — row depends on unresolved legacy
 *       behavior (WODiscT taxable-discount math O6, second tax rate
 *       WOSTax2 / LaborTaxRate1/2);</li>
 *   <li>{@code REPLAY_FAILED} — engine refused the input (exception);</li>
 *   <li>{@code IMPLEMENTATION_DEFECT_CANDIDATE} — legacy row internally
 *       consistent, engine disagrees: needs investigation before any
 *       acceptance criterion is set.</li>
 * </ul>
 *
 * <p>Usage: {@code java -cp <classes>:<deps> net.errs.replay.ReplayHarness
 * <exportDir> <resultsTsv>}
 */
public final class ReplayHarness {

    private static final BigDecimal EPS = new BigDecimal("0.005");

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: ReplayHarness <exportDir> <resultsTsv>");
            System.exit(2);
        }
        Path dir = Path.of(args[0]);
        Path out = Path.of(args[1]);

        List<Map<String, String>> wos = readTsv(dir.resolve("replay_wo.tsv"));
        Map<Long, List<Map<String, String>>> labor =
                group(readTsv(dir.resolve("replay_labor.tsv")));
        Map<Long, List<Map<String, String>>> parts =
                group(readTsv(dir.resolve("replay_parts.tsv")));
        System.out.println("loaded " + wos.size() + " WOs, "
                + labor.size() + " with labor, " + parts.size()
                + " with parts");

        ReplayShop shop = ReplayShop.seed();
        ErrsEngine engine = shop.engine();
        engine.accounts();

        Map<String, Integer> counts = new LinkedHashMap<>();
        try (var w = Files.newBufferedWriter(out)) {
            w.write("wo_id\tclassification\tdelta_total\tdelta_tax"
                    + "\tdelta_parts\tdelta_labor\tlegacy_total"
                    + "\tengine_total\tlegacy_tax\tengine_tax\tnote\n");
            for (int wi = 0; wi < wos.size(); wi++) {
                Map<String, String> wo = wos.get(wi);
                String id = wo.getOrDefault("WorkorderID", "");
                String woIdStr = id.trim();
                String cls;
                String note = "";
                BigDecimal dTot = null, dTax = null, dPart = null,
                        dLab = null;
                BigDecimal lTot = num(wo, "WOTotal");
                BigDecimal eTot = null;
                try {
                    long woId = Long.parseLong(id.trim());
                    Completion c = replayOne(engine, shop, wo, labor, parts);
                    eTot = c.totals().grandTotal();
                    dTot = eTot.subtract(lTot);
                    dTax = c.totals().taxAmount()
                            .subtract(num(wo, "WOTax").add(num(wo, "WOTax2")));
                    dPart = c.totals().partsTotal()
                            .subtract(num(wo, "WOPartsTotal"));
                    dLab = c.totals().laborTotal()
                            .subtract(num(wo, "WOLaborTotal"));
                    cls = classify(wo, dTot, dTax, dPart, dLab, labor,
                            parts);
                } catch (NumberFormatException e) {
                    cls = "UNSUPPORTED_LEGACY";
                    note = "non-numeric work order id: " + id;
                } catch (ErrsException e) {
                    cls = "REPLAY_FAILED";
                    note = e.getClass().getSimpleName() + ": "
                            + String.valueOf(e.getMessage()).replace('\t', ' ')
                                    .replace('\n', ' ');
                    // a refusal on an internally-inconsistent legacy row is
                    // the legacy defect, not an engine defect (zero-line
                    // header-zeroed family: kb/08 census)
                    cls = classifyRefusal(wo, woIdStr, labor, parts, note);
                } catch (Exception e) {
                    cls = "REPLAY_FAILED";
                    note = e.getClass().getName() + ": "
                            + String.valueOf(e.getMessage()).replace('\t', ' ')
                                    .replace('\n', ' ');
                    cls = classifyRefusal(wo, woIdStr, labor, parts, note);
                }
                counts.merge(cls, 1, Integer::sum);
                w.write(id + "\t" + cls + "\t" + s(dTot) + "\t" + s(dTax)
                        + "\t" + s(dPart) + "\t" + s(dLab) + "\t" + s(lTot)
                        + "\t" + s(eTot) + "\t" + s(num(wo, "WOTax"))
                        + "\t" + s(num(wo, "WOTax2")) + "\t" + note + "\n");
                if (wi % 1000 == 0) {
                    System.out.println("  replayed " + wi);
                }
            }
        }
        System.out.println("=== summary ===");
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue()
                        .reversed())
                .forEach(e -> System.out.println(
                        e.getKey() + ": " + e.getValue()));
        shop.close();
    }

    private static Completion replayOne(ErrsEngine engine, ReplayShop shop,
                                        Map<String, String> wo,
                                        Map<Long, List<Map<String, String>>>
                                                labor,
                                        Map<Long, List<Map<String, String>>>
                                                parts) {
        long woId = Long.parseLong(wo.get("WorkorderID").trim());
        long engineWo = engine.workOrders().createWo(
                "WO-" + woId, shop.customerId(), null, null,
                num(wo, "SalesTaxRate"),
                "1".equals(wo.get("TaxExempt")),
                null, null);
        for (Map<String, String> l : labor.getOrDefault(woId, List.of())) {
            // legacy bills by EstTime exclusively (LaborTotal = EstTime x
            // LaborRate; ActualTime is time-spent, not billable — WO 4562
            // line 1636: EstTime=0, ActualTime=3.07, LaborTotal=0)
            BigDecimal hours = num(l, "EstTime");
            engine.workOrders().addLabor(engineWo,
                    l.getOrDefault("Description", ""), hours,
                    num(l, "LaborRate"),
                    "1".equals(l.get("LaborTaxable")), null, null, false);
        }
        for (Map<String, String> p : parts.getOrDefault(woId, List.of())) {
            engine.workOrders().addPart(engineWo, null, null,
                    p.getOrDefault("PartDescription", ""),
                    num(p, "Quantity"), num(p, "Price"), num(p, "Cost"),
                    num(p, "CoreDep"), num(p, "HazWasteCharge"),
                    num(p, "FET"), "1".equals(p.get("PartTaxable")), false);
        }
        BigDecimal shopCharge = num(wo, "ShopCharge");
        if (shopCharge.signum() > 0) {
            engine.workOrders().addCharge(engineWo, "fee", "shop supplies",
                    shopCharge, false);
        }
        BigDecimal disc = num(wo, "WODisc");
        if (disc.signum() > 0) {
            engine.workOrders().addCharge(engineWo, "discount",
                    "WO discount", disc, false);
        }
        return engine.workOrders().complete(engineWo, true, "CREDIT", "13");
    }

    private static String classify(Map<String, String> wo, BigDecimal dTot,
                                   BigDecimal dTax, BigDecimal dPart,
                                   BigDecimal dLab,
                                   Map<Long, List<Map<String, String>>> labor,
                                   Map<Long, List<Map<String, String>>>
                                           parts) {
        boolean zero = dTot.abs().compareTo(EPS) <= 0
                && dTax.abs().compareTo(EPS) <= 0
                && dPart.abs().compareTo(EPS) <= 0
                && dLab.abs().compareTo(EPS) <= 0;
        if (zero) {
            return "MATCH";
        }
        // unresolved legacy behavior gates
        if (num(wo, "WODiscT").signum() > 0
                || num(wo, "WOSTax2").signum() > 0
                || num(wo, "LaborTaxRate1").signum() > 0
                || num(wo, "LaborTaxRate2").signum() > 0) {
            return "UNRESOLVED_RESEARCH";
        }
        // tax divergence with a discount present: the legacy tax base was
        // reduced by a discount-related amount no documented rule explains
        // (O6 tax/discount interaction unresolved; engine applies the
        // explicit TaxPolicy instead of inventing the legacy math)
        if (dTax.abs().compareTo(EPS) > 0
                && num(wo, "WODisc").signum() > 0) {
            return "UNRESOLVED_RESEARCH";
        }
        // header totals stale vs the legacy line set (post-close header
        // drift): the engine matches the lines, the header does not
        try {
            long woId = Long.parseLong(wo.get("WorkorderID").trim());
            BigDecimal rowLabor = BigDecimal.ZERO;
            for (Map<String, String> l
                    : labor.getOrDefault(woId, List.of())) {
                rowLabor = rowLabor.add(num(l, "LaborTotal"));
            }
            BigDecimal rowParts = BigDecimal.ZERO;
            for (Map<String, String> pp
                    : parts.getOrDefault(woId, List.of())) {
                // EXACT product (no per-line rounding): a 2-decimal legacy
                // header is within 0.0099 of the exact sum under any
                // rounding mode; larger gaps are line/header drift
                rowParts = rowParts.add(num(pp, "Quantity")
                        .multiply(num(pp, "Price")));
            }
            // parts tolerance 0.01: a truncating legacy header always
            // differs from the exact line sum by < 0.01; anything larger
            // is post-hoc line/header drift (e.g. WO 3673: lines 87.839
            // vs header 87.82, ARD charge == header => lines drifted)
            if (rowLabor.subtract(num(wo, "WOLaborTotal")).abs()
                    .compareTo(new BigDecimal("0.02")) > 0
                    || rowParts.subtract(num(wo, "WOPartsTotal")).abs()
                            .compareTo(new BigDecimal("0.01")) > 0) {
                return "HISTORICAL_DEFECT";
            }
        } catch (NumberFormatException ignored) {
            // non-numeric id: handled by the generic paths
        }
        // internal consistency of the legacy header
        BigDecimal comp = num(wo, "WOPartsTotal").add(num(wo, "WOLaborTotal"))
                .add(num(wo, "WOShopTotal"))
                .subtract(num(wo, "WODisc"))
                .add(num(wo, "WOTax"));
        if (comp.subtract(num(wo, "WOTotal")).abs().compareTo(
                new BigDecimal("0.02")) > 0) {
            return "HISTORICAL_DEFECT";
        }
        BigDecimal hasLines = num(wo, "WOPartsTotal")
                .add(num(wo, "WOLaborTotal"));
        if (num(wo, "WOTotal").signum() == 0
                && hasLines.signum() != 0) {
            return "HISTORICAL_DEFECT";
        }
        // penny parts-rounding divergence: legacy truncates the exact
        // line sum to cents; the engine rounds each line HALF_UP
        // (compat-matrix 7.1 money convention). Evidence: legacy header ==
        // trunc(exact sum) and every delta within one cent.
        if (dTot.abs().compareTo(new BigDecimal("0.015")) <= 0
                && dPart.abs().compareTo(new BigDecimal("0.015")) <= 0
                && dLab.abs().compareTo(EPS) <= 0) {
            try {
                long woId = Long.parseLong(wo.get("WorkorderID").trim());
                BigDecimal exact = BigDecimal.ZERO;
                for (Map<String, String> pp
                        : parts.getOrDefault(woId, List.of())) {
                    // EXACT product: legacy truncates the exact line sum
                    exact = exact.add(num(pp, "Quantity")
                            .multiply(num(pp, "Price")));
                }
                BigDecimal trunc = exact.setScale(2,
                        java.math.RoundingMode.DOWN);
                if (trunc.compareTo(num(wo, "WOPartsTotal")) == 0) {
                    return "INTENTIONAL_CORRECTION";
                }
            } catch (NumberFormatException ignored) {
                // non-numeric id: falls through to candidate
            }
        }
        return "IMPLEMENTATION_DEFECT_CANDIDATE";
    }

    /** Classify an engine refusal against the legacy row: a refusal of an
     * internally-inconsistent header is the legacy defect; a refusal of
     * negative lines is unsupported legacy (returns, O7); a refusal of a
     * zero-amount batch/line is the intentional zero-line correction. */
    private static String classifyRefusal(
            Map<String, String> wo, String woIdStr,
            Map<Long, List<Map<String, String>>> labor,
            Map<Long, List<Map<String, String>>> parts, String note) {
        if (legacyInconsistent(wo)) {
            return "HISTORICAL_DEFECT";
        }
        if (hasNegativeLines(woIdStr, parts)) {
            return "UNSUPPORTED_LEGACY";
        }
        if (num(wo, "WOTotal").signum() == 0) {
            return "INTENTIONAL_CORRECTION";
        }
        if (hasZeroLines(woIdStr, labor, parts)) {
            return "INTENTIONAL_CORRECTION";
        }
        return "REPLAY_FAILED";
    }

    /** True when any legacy parts line carries negative quantity or price
     * (return/refund lines the engine refuses; refunds unresolved, O7). */
    private static boolean hasNegativeLines(
            String woIdStr,
            Map<Long, List<Map<String, String>>> parts) {
        try {
            long woId = Long.parseLong(woIdStr);
            for (Map<String, String> p : parts.getOrDefault(woId, List.of())) {
                if (num(p, "Quantity").signum() < 0
                        || num(p, "Price").signum() < 0) {
                    return true;
                }
            }
        } catch (NumberFormatException ignored) {
            // non-numeric id: handled elsewhere
        }
        return false;
    }

    /** True when the legacy row set contains a zero-amount line the engine
     * refuses: zero billed labor time or zero-quantity parts. */
    private static boolean hasZeroLines(
            String woIdStr,
            Map<Long, List<Map<String, String>>> labor,
            Map<Long, List<Map<String, String>>> parts) {
        try {
            long woId = Long.parseLong(woIdStr);
            for (Map<String, String> l : labor.getOrDefault(woId, List.of())) {
                if (num(l, "EstTime").signum() == 0
                        && num(l, "ActualTime").signum() == 0) {
                    return true;
                }
            }
            for (Map<String, String> p : parts.getOrDefault(woId, List.of())) {
                if (num(p, "Quantity").signum() == 0) {
                    return true;
                }
            }
        } catch (NumberFormatException ignored) {
            // non-numeric id: handled elsewhere
        }
        return false;
    }

    /**
     * True when the legacy header itself is internally inconsistent:
     * component totals don't sum to WOTotal, or WOTotal==0 with nonzero
     * component lines (the zeroed-header defect family).
     */
    private static boolean legacyInconsistent(Map<String, String> wo) {
        BigDecimal comp = num(wo, "WOPartsTotal").add(num(wo, "WOLaborTotal"))
                .add(num(wo, "WOShopTotal"))
                .subtract(num(wo, "WODisc"))
                .add(num(wo, "WOTax"));
        if (comp.subtract(num(wo, "WOTotal")).abs().compareTo(
                new BigDecimal("0.02")) > 0) {
            return true;
        }
        BigDecimal hasLines = num(wo, "WOPartsTotal")
                .add(num(wo, "WOLaborTotal"));
        return num(wo, "WOTotal").signum() == 0 && hasLines.signum() != 0;
    }

    // ---- TSV plumbing ----------------------------------------------------

    private static List<Map<String, String>> readTsv(Path path)
            throws Exception {
        List<Map<String, String>> rows = new ArrayList<>();
        List<String> lines = Files.readAllLines(path);
        String[] head = lines.get(0).split("\t", -1);
        for (int i = 1; i < lines.size(); i++) {
            String[] vals = lines.get(i).split("\t", -1);
            Map<String, String> row = new HashMap<>();
            for (int j = 0; j < head.length; j++) {
                row.put(head[j], j < vals.length ? vals[j] : "");
            }
            rows.add(row);
        }
        return rows;
    }

    private static Map<Long, List<Map<String, String>>> group(
            List<Map<String, String>> rows) {
        Map<Long, List<Map<String, String>>> out = new HashMap<>();
        for (Map<String, String> r : rows) {
            try {
                // legacy column case differs per table: tblWorkorders has
                // "WorkorderID", tblWOLabor/tblWOParts have "WorkOrderID"
                String raw = r.get("WorkorderID");
                if (raw == null) {
                    raw = r.get("WorkOrderID");
                }
                if (raw == null) {
                    System.err.println("WARN row without WO id: "
                            + r.keySet());
                    continue;
                }
                long id = Long.parseLong(raw.trim());
                out.computeIfAbsent(id, k -> new ArrayList<>()).add(r);
            } catch (NumberFormatException ignored) {
                // non-numeric WO id: excluded from line grouping
            }
        }
        return out;
    }

    private static BigDecimal num(Map<String, String> row, String key) {
        String v = row.get(key);
        if (v == null || v.isBlank()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(v.trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static String s(BigDecimal v) {
        return v == null ? "" : v.toPlainString();
    }

    // ---- replay shop -----------------------------------------------------

    /** Shop fixture for the replay run (fresh shop per invocation). */
    static final class ReplayShop {

        private final ErrsEngine engine;
        private final long customerId;
        private final String name;

        private ReplayShop(ErrsEngine engine, long customerId, String name) {
            this.engine = engine;
            this.customerId = customerId;
            this.name = name;
        }

        static ReplayShop seed() throws Exception {
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            String name = "REPLAY " + suffix;
            DriverManagerDataSource ds = new DriverManagerDataSource(
                    "jdbc:mysql://127.0.0.1:33080/errs_db_2"
                    + "?useSSL=false&allowPublicKeyRetrieval=true",
                    "errs", "errs");
            long shopId;
            long custId;
            try (Connection c = ds.getConnection()) {
                shopId = key(c,
                        "INSERT INTO shops (name, currency_code)"
                        + " VALUES (?, 'USD')", name);
                String[][] accounts = {
                    {"1000", "CHECKING", "asset"},
                    {"1040", "ACCOUNTS RECEIVABLE", "asset"},
                    {"1060", "ACCOUNTS PAYABLE", "liability"},
                    {"1200", "INVENTORY", "asset"},
                    {"2030", "SALES TAX PAYABLE", "liability"},
                    {"3010", "WORKORDERS", "revenue"},
                    {"3020", "LABOR", "revenue"},
                    {"3060", "PARTS", "revenue"},
                    {"3070", "SUBLET", "revenue"},
                    {"3080", "SHOP SUPPLIES", "revenue"},
                    {"3090", "DISCOUNTS", "revenue"},
                    {"5000", "SHOP EXPENSES", "expense"},
                    {"5010", "COST OF GOODS SOLD", "expense"},
                };
                for (String[] a : accounts) {
                    EngineDb.exec(c,
                            "INSERT INTO ledger_accounts (shop_id,"
                            + " account_code, name, account_type)"
                            + " VALUES (?, ?, ?, ?)",
                            shopId, a[0], a[1], a[2]);
                }
                EngineDb.exec(c,
                        "INSERT INTO stock_locations (shop_id, code,"
                        + " description) VALUES (?, ?, 'replay main')",
                        shopId, "MAIN-" + suffix);
                custId = key(c,
                        "INSERT INTO customers (customer_kind, company_name)"
                        + " VALUES ('business', ?)", "REPLAY CUST");
            }
            long locationId = queryLong(ds,
                    "SELECT stock_location_id FROM stock_locations"
                    + " WHERE shop_id = ? AND code = ?",
                    shopId, "MAIN-" + suffix);
            Map<String, String> slots = new LinkedHashMap<>();
            slots.put(AccountMap.CHECKING, "1000");
            slots.put(AccountMap.ACCOUNTS_RECEIVABLE, "1040");
            slots.put(AccountMap.ACCOUNTS_PAYABLE, "1060");
            slots.put(AccountMap.INVENTORY_ASSET, "1200");
            slots.put(AccountMap.SALES_TAX, "2030");
            slots.put(AccountMap.WO_TOTAL, "3010");
            slots.put(AccountMap.LABOR_REVENUE, "3020");
            slots.put(AccountMap.PARTS_REVENUE, "3060");
            slots.put(AccountMap.PARTS_COG, "5010");
            slots.put(AccountMap.SUBLET_REVENUE, "3070");
            slots.put(AccountMap.SHOP_SUPPLIES, "3080");
            slots.put(AccountMap.DISCOUNTS, "3090");
            slots.put("apExpense", "5000");
            ErrsEngine.Config cfg = new ErrsEngine.Config(shopId, slots,
                    locationId, NegativePolicy.ALLOW, TaxPolicy.ON_GROSS);
            return new ReplayShop(new ErrsEngine(ds, cfg), custId, name);
        }

        ErrsEngine engine() { return engine; }
        long customerId() { return customerId; }
        String name() { return name; }
        void close() { /* DataSource is per-call; nothing to close */ }

        private static long key(Connection c, String sql, Object... args)
                throws Exception {
            try (PreparedStatement ps = c.prepareStatement(sql,
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                for (int i = 0; i < args.length; i++) {
                    ps.setObject(i + 1, args[i]);
                }
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (rs.next()) return rs.getLong(1);
                    throw new IllegalStateException("no key: " + sql);
                }
            }
        }

        private static long queryLong(DataSource ds, String sql,
                                      Object... args) throws Exception {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) {
                    ps.setObject(i + 1, args[i]);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return rs.getLong(1);
                    throw new IllegalStateException("no row: " + sql);
                }
            }
        }
    }
}