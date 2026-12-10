package net.errs.engine;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import net.errs.engine.EngineDb.RowMapper;

/**
 * Config-driven account selection (kb/08 §5.4).
 *
 * <p>Replaces legacy tblMCIAcct. Slots name the business event; each slot
 * maps to a ledger account CODE which must exist and be active in
 * {@code ledger_accounts}. There is NO silent fallback: a missing or
 * inactive slot throws {@link ErrsException.Mapping} at post time
 * (legacy parked cost in CHECKING because AcctWOPartsCOG was empty —
 * corrected: the deployment must configure an explicit COG account).
 *
 * <p>Instances are immutable and cache account_code -> ledger_account_id
 * for one shop. Build per shop via {@link #load(Connection, long)}.
 */
public final class AccountMap {

    /** Canonical slot names (superset of legacy tblMCIAcct, ERRS-defined). */
    public static final String WO_TOTAL = "woTotal";          // legacy 3010
    public static final String LABOR_REVENUE = "laborRevenue"; // 3020
    public static final String PARTS_REVENUE = "partsRevenue"; // 3060
    public static final String PARTS_COG = "partsCog";         // legacy EMPTY->Checking
    public static final String SUBLET_REVENUE = "subletRevenue"; // 3070
    public static final String SHOP_SUPPLIES = "shopSupplies"; // 3080
    public static final String SALES_TAX = "salesTax";         // 2030
    public static final String DISCOUNTS = "discounts";        // 3090
    public static final String ACCOUNTS_RECEIVABLE = "ar";     // 1040
    public static final String ACCOUNTS_PAYABLE = "ap";        // 1060
    public static final String CHECKING = "checking";          // 1000
    /** Inventory asset account (ERRS addition: legacy parked cost in
     *  Checking with no COGS; corrected entries need a true asset credit). */
    public static final String INVENTORY_ASSET = "inventoryAsset";

    private final long shopId;
    private final Map<String, String> slotToCode;
    private final Map<String, Long> codeToId;

    private AccountMap(long shopId, Map<String, String> slotToCode,
                       Map<String, Long> codeToId) {
        this.shopId = shopId;
        this.slotToCode = slotToCode;
        this.codeToId = codeToId;
    }

    /**
     * Load the shop's account map. {@code slots} maps slot name -> account
     * code. Every code must exist in ledger_accounts for the shop and be
     * active; otherwise Mapping exception listing the offenders.
     */
    public static AccountMap load(Connection conn, long shopId,
                                  Map<String, String> slots)
            throws SQLException {
        Map<String, Long> codeToId = new HashMap<>();
        if (!slots.isEmpty()) {
            var in = String.join(",", slots.values().stream().distinct()
                    .map(v -> "?").toList());
            var sql = "SELECT account_code, ledger_account_id FROM ledger_accounts"
                    + " WHERE shop_id = ? AND account_code IN (" + in + ") AND active = TRUE";
            Object[] args = new Object[(int) slots.values().stream().distinct().count() + 1];
            args[0] = shopId;
            int i = 1;
            for (String code : slots.values().stream().distinct().toList()) {
                args[i++] = code;
            }
            for (var row : EngineDb.queryList(conn, sql,
                    (RowMapper<Object[]>) rs -> new Object[]{
                            rs.getString(1), rs.getLong(2)}, args)) {
                codeToId.put((String) row[0], (Long) row[1]);
            }
        }
        var missing = slots.entrySet().stream()
                .filter(e -> !codeToId.containsKey(e.getValue()))
                .map(e -> e.getKey() + "->" + e.getValue())
                .sorted()
                .toList();
        if (!missing.isEmpty()) {
            throw new ErrsException.Mapping(
                    "account map slots missing/inactive: " + missing);
        }
        return new AccountMap(shopId, Map.copyOf(slots), Map.copyOf(codeToId));
    }

    public long shopId() {
        return shopId;
    }

    /** ledger_account_id for a slot; Mapping exception when unconfigured. */
    public long accountFor(String slot) {
        String code = slotToCode.get(slot);
        if (code == null) {
            throw new ErrsException.Mapping("account slot not configured: " + slot);
        }
        Long id = codeToId.get(code);
        if (id == null) {
            throw new ErrsException.Mapping(
                    "account code no longer resolvable for slot " + slot
                    + " (code " + code + ")");
        }
        return id;
    }

    /** ledger_account_id for a raw account code (must exist+active). */
    public long accountForCode(String code) {
        Long id = codeToId.get(code);
        if (id == null) {
            throw new ErrsException.Mapping("unknown/inactive account code: " + code);
        }
        return id;
    }

    public String codeFor(String slot) {
        String code = slotToCode.get(slot);
        if (code == null) {
            throw new ErrsException.Mapping("account slot not configured: " + slot);
        }
        return code;
    }
}
