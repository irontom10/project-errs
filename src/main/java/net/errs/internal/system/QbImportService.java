package net.errs.internal.system;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.AccountMap;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineHolder;
import net.errs.engine.ErrsException;
import net.errs.engine.gl.JournalPoster;

/**
 * frmImportFromQB (kb/15) — QuickBooks .iif import: the mirror of the
 * frmQBExport surface ({@link InterchangeExportService} +
 * {@link QbIif#write}). Every parsed transaction lands in the engine
 * journal through the ONE accounting implementation
 * ({@link JournalPoster}): double-entry, shop-scoped, atomic, audited.
 *
 * <p><b>Inverse field map</b> (export side cited per line in
 * PARITY-QBIIF.md):</p>
 * <ul>
 *   <li>TRNS row (export: QbIif.write — ACCNT = drSlot label,
 *       AMOUNT = +WO total, DOCNUM = WO#): the TRNS amount becomes the
 *       entry's debit side when positive, credit side when negative
 *       (the sign convention the writer produces: TRNS is the Dr side);</li>
 *   <li>SPL rows (export: QbIif.split — ACCNT = slot label,
 *       AMOUNT = −group amount): a negative SPL is the credit side; a
 *       POSITIVE SPL is the discount balancing row (the writer keeps
 *       the discount positive so the transaction sums to zero), hence
 *       a debit side;</li>
 *   <li>zero-amount SPL rows are dropped: the writer emits unused
 *       groups at 0.00 and {@link JournalPoster} rejects zero-amount
 *       lines (legacy defect class kb/08 §5.3);</li>
 *   <li>account labels resolve back through the SAME shop mapping the
 *       export read: qbLabels (slot→label, shop_preferences qb* keys)
 *       inverted to label→slot, then slot→code via EngineHolder
 *       slotDefaults + per-shop accountSlot.* overrides →
 *       {@link AccountMap}; a label no slot owns falls back to an
 *       exact (case-insensitive) ledger_accounts.name match. An
 *       unresolvable label fails closed with Validation — the same
 *       guard shape as the export's requireQbAccounts, never a
 *       silent fallback (kb/08 §5.4).</li>
 * </ul>
 *
 * <p><b>Duplicate-import protection</b> (decision, documented per
 * kb/15 task): JournalPoster idempotency on
 * (shop_id, source_kind='qb_iif_import', source_reference). When every
 * TRNS carries a unique non-blank DOCNUM (≤ 80 chars) the reference is
 * the DOCNUM — stable WO-keyed protection across files (re-importing a
 * WO number is a Duplicate). Otherwise the reference is
 * SHA-256(file)/16 + sequence — file-content protection for files
 * without stable keys. Any Duplicate aborts the WHOLE import (one
 * transaction, nothing partially written).</p>
 */
public class QbImportService {

    /** source_kind stamped on imported journal entries. */
    public static final String SOURCE_KIND = "qb_iif_import";

    /** Audit action for one import run. */
    public static final String AUDIT_ACTION = "QB_IIF_IMPORT";

    /** Outcome of one import run. */
    public record ImportOutcome(String fileName, String fileHash,
                                int transactions, List<Long> entryIds,
                                String dedupMode) {}

    private final DataSource ds;
    private final ShopContext shop;
    private final JournalPoster poster;

    public QbImportService(DataSource ds, ShopContext shop) {
        this.ds = ds;
        this.shop = shop;
        this.poster = new JournalPoster(new EngineDb(ds), shop.shopId());
    }

    /**
     * Parse and post one .iif file. Parsing happens first (a malformed
     * file fails before the database is touched); posting, the audit
     * row and nothing else share ONE transaction. The caller must have
     * bound the audit actor (the controller does, like every other
     * mutating endpoint).
     */
    public ImportOutcome importIif(byte[] bytes, String fileName,
                                   long userId) {
        List<QbIif.Tx> txs = QbIif.read(bytes);
        if (txs.isEmpty()) {
            throw new ErrsException.Validation(
                    "The file contains no transactions.");
        }
        String hash = sha256(bytes);
        String mode = dedupMode(txs);
        return new EngineDb(ds).inTx(conn -> {
                AccountMap accounts;
                try {
                    accounts = loadAccounts(conn);
                } catch (ErrsException.Mapping e) {
                    // Mapping would surface as 500; an incomplete shop
                    // account map is a fail-closed import guard (400).
                    throw new ErrsException.Validation(
                            "QB import: shop account map incomplete ("
                            + e.getMessage() + ") — configure the account"
                            + " slots in Company Information. Nothing was"
                            + " imported.");
                }
                Map<String, String> labelToSlot =
                        inverseLabels(InterchangeExportService
                                .qbLabels(conn, shop.shopId()));
                Map<String, Long> nameToAccount = accountNames(conn);
                // Resolve every label BEFORE posting: one fail-closed
                // error listing all offenders, never a half-mapped file.
                List<String> unresolved = new ArrayList<>();
                for (QbIif.Tx t : txs) {
                    resolve(t.trns(), labelToSlot, accounts,
                            nameToAccount, unresolved);
                    for (QbIif.Row s : t.splits()) {
                        resolve(s, labelToSlot, accounts,
                                nameToAccount, unresolved);
                    }
                }
                if (!unresolved.isEmpty()) {
                    throw new ErrsException.Validation(
                            "QB import: cannot resolve account label(s) "
                            + unresolved + " — set the matching QB account"
                            + " in Company Information (Interfaces"
                            + " preferences) or use ledger account names."
                            + " Nothing was imported.");
                }
                List<Long> entryIds = new ArrayList<>();
                for (int i = 0; i < txs.size(); i++) {
                    QbIif.Tx t = txs.get(i);
                    String reference = "docnum".equals(mode)
                            ? t.trns().docNum()
                            : hash + "-" + (i + 1);
                    long entryId = poster.post(conn,
                            new JournalPoster.Request(
                                    t.trns().date(), SOURCE_KIND,
                                    reference, description(t),
                                    buildLines(t, labelToSlot, accounts,
                                            nameToAccount, unresolved)));
                    entryIds.add(entryId);
                }
                EngineAudit.detail(conn, AUDIT_ACTION,
                        "shop/" + shop.shopId(), "file=" + fileName,
                        "transactions=" + txs.size() + "; entries="
                        + entryIds + "; hash=" + hash + "; dedup=" + mode
                        + "; user=" + userId);
                return new ImportOutcome(fileName, hash, txs.size(),
                        entryIds, mode);
            });
    }

    // ------------------------------------------------------------------
    // mapping
    // ------------------------------------------------------------------

    /** Export slot -> journal lines (the inverse of QbIif.write).
     *  Labels were resolved (and validated) before this runs, so
     *  {@code unresolved} stays empty; it is threaded through only to
     *  keep one resolver contract. */
    private List<JournalPoster.Line> buildLines(
            QbIif.Tx t, Map<String, String> labelToSlot,
            AccountMap accounts, Map<String, Long> nameToAccount,
            List<String> unresolved) {
        List<JournalPoster.Line> lines = new ArrayList<>();
        QbIif.Row trns = t.trns();
        BigDecimal amount = trns.amount();
        if (amount.signum() > 0) {
            lines.add(JournalPoster.Line.dr(
                    resolve(trns, labelToSlot, accounts, nameToAccount,
                            unresolved),
                    amount, trns.account()));
        } else if (amount.signum() < 0) {
            lines.add(JournalPoster.Line.cr(
                    resolve(trns, labelToSlot, accounts, nameToAccount,
                            unresolved),
                    amount.abs(), trns.account()));
        }
        for (QbIif.Row s : t.splits()) {
            BigDecimal v = s.amount();
            if (v.signum() > 0) {
                lines.add(JournalPoster.Line.dr(
                        resolve(s, labelToSlot, accounts,
                                nameToAccount, unresolved),
                        v, s.account()));
            } else if (v.signum() < 0) {
                lines.add(JournalPoster.Line.cr(
                        resolve(s, labelToSlot, accounts,
                                nameToAccount, unresolved),
                        v.abs(), s.account()));
            }
            // Zero rows dropped: writer emits unused groups at 0.00 and
            // JournalPoster rejects zero-amount lines.
        }
        return lines;
    }

    /** Label -> slot -> ledger_account_id; name match as fallback.
     *  Unresolvable labels are collected, never thrown per-row. */
    private long resolve(QbIif.Row row, Map<String, String> labelToSlot,
                         AccountMap accounts,
                         Map<String, Long> nameToAccount,
                         List<String> unresolved) {
        String label = row.account() == null
                ? "" : row.account().trim();
        String key = label.toLowerCase(Locale.US);
        String slot = labelToSlot.get(key);
        if (slot != null) {
            String canonical = canonicalSlot(slot);
            if (canonical != null) {
                return accounts.accountFor(canonical);
            }
        }
        Long byName = nameToAccount.get(key);
        if (byName != null) {
            return byName;
        }
        if (!unresolved.contains(label)) {
            unresolved.add(label);
        }
        return 0;
    }

    /** Export slot name -> canonical AccountMap slot. "other" has no
     *  canonical slot (the writer never emits one; qbOtherIncome is
     *  the discount label's source). */
    private static String canonicalSlot(String slot) {
        return switch (slot) {
            case "ar" -> AccountMap.ACCOUNTS_RECEIVABLE;
            case "checking" -> AccountMap.CHECKING;
            case "labor" -> AccountMap.LABOR_REVENUE;
            case "parts" -> AccountMap.PARTS_REVENUE;
            case "sublet" -> AccountMap.SUBLET_REVENUE;
            case "shop" -> AccountMap.SHOP_SUPPLIES;
            case "tax" -> AccountMap.SALES_TAX;
            case "discount" -> AccountMap.DISCOUNTS;
            default -> null;
        };
    }

    /** slot→label inverted to lowercase label→slot. qbLabels' slot
     *  order puts discount before other, so the shared qbOtherIncome
     *  label resolves to the discount slot (the only positive-SPL
     *  writer row). */
    private static Map<String, String> inverseLabels(
            Map<String, String> labels) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : labels.entrySet()) {
            String label = e.getValue() == null
                    ? "" : e.getValue().trim();
            if (!label.isEmpty()) {
                out.putIfAbsent(label.toLowerCase(Locale.US), e.getKey());
            }
        }
        return out;
    }

    /** Shop ledger account names (lowercase) -> ledger_account_id,
     *  active only — the fallback label resolver. */
    private Map<String, Long> accountNames(Connection conn)
            throws SQLException {
        Map<String, Long> out = new HashMap<>();
        for (var row : EngineDb.queryList(conn,
                "SELECT ledger_account_id, name FROM ledger_accounts"
                + " WHERE shop_id = ? AND active = TRUE",
                (EngineDb.RowMapper<Object[]>) rs -> new Object[]{
                        rs.getLong(1), rs.getString(2)},
                shop.shopId())) {
            out.put(((String) row[1]).toLowerCase(Locale.US),
                    (Long) row[0]);
        }
        return out;
    }

    /** Slot→code map: EngineHolder defaults + per-shop
     *  accountSlot.* overrides (EngineHolder's shop-scoped precedence;
     *  the env-level errs.account-slots.* knob is unset in every
     *  deployed config). */
    private AccountMap loadAccounts(Connection conn) throws SQLException {
        Map<String, String> slots = EngineHolder.slotDefaults();
        for (String slot : slots.keySet()) {
            String pref = EngineDb.querySingle(conn,
                    "SELECT pref_value FROM shop_preferences"
                    + " WHERE shop_id = ? AND pref_key = ?",
                    rs -> rs.getString(1), shop.shopId(),
                    EngineHolder.slotPrefKey(slot));
            if (pref != null && !pref.isBlank()) {
                slots.put(slot, pref.trim());
            }
        }
        return AccountMap.load(conn, shop.shopId(), slots);
    }

    /** Entry description: the file's MEMO (the writer's "WO # ..."
     *  shape), else a deterministic fallback. */
    private static String description(QbIif.Tx t) {
        String memo = t.trns().memo();
        if (memo != null && !memo.isBlank()) {
            return memo.trim();
        }
        return "QB IIF import transaction " + t.trnsId();
    }

    // ------------------------------------------------------------------
    // duplicate-import protection
    // ------------------------------------------------------------------

    /** "docnum" when every TRNS carries a unique non-blank DOCNUM
     *  (≤ 80 chars, fits source_reference); otherwise "hash". */
    private static String dedupMode(List<QbIif.Tx> txs) {
        Set<String> seen = new HashSet<>();
        for (QbIif.Tx t : txs) {
            String doc = t.trns().docNum() == null
                    ? "" : t.trns().docNum().trim();
            if (doc.isEmpty() || doc.length() > 80 || !seen.add(doc)) {
                return "hash";
            }
        }
        return "docnum";
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
