package net.errs.internal.system;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import org.springframework.stereotype.Service;

/**
 * Legacy system/interchange exports: frmQBExport (Export To QuickBooks)
 * and frmPeachExport/frmPAWExport/frmPAWDisconnect (Export to
 * Peachtree), plus the frmQBUnckeck undo.
 *
 * <p>Legacy contract (kb/07-vm-lab.md QB export live-verified
 * snap12&#8594;13; corpus 84926/85436/84049; kb/08 §7):</p>
 * <ul>
 *   <li>export set = work orders with DateFinished between the
 *       Beginning/Ending dates, Inprogress=0 (finished), not already
 *       sent; "Include Previously Sent" adds the already-sent rows;
 *       "Include UnPaid AR Work Orders?" adds the rows whose AR is
 *       still unpaid (live: WO 17948 Net-15 unpaid was included ONLY
 *       because the box was checked, so the base set excludes unpaid
 *       AR rows).</li>
 *   <li>the export's ONLY database write is the per-WO sent flag
 *       (tblWorkorders.SentToQB / SentToPeach); the per-slot
 *       SentToQB1-6/QB1-6 columns are dead fields in the historical
 *       population and are NOT modelled. ERRS keeps the flag in
 *       {@code export_marks} with exported/undone stamps so the
 *       frmQBUnckeck undo is auditable (migration 0020).</li>
 *   <li>QB file = QuickBooks Integ (.iif): header rows !TRNS/!SPL/
 *       !ENDTRNS define the field maps, then ONE GENERAL JOURNAL
 *       transaction per exported WO — TRNS line AMOUNT = +WOTotal
 *       (the Dr side), DOCNUM = WO#, MEMO = "WO # &lt;WO&gt;  &lt;Customer&gt;  &lt;Lic#&gt;",
 *       NAME = customer, DATE = export date; SPL lines mirror the
 *       close-out GL credit side grouped for QB (parts = margin+cost
 *       combined, labor, sublet, shop) plus the tax line NAME
 *       "State Board of Equalization" (0.00 for tax-exempt WOs).</li>
 *   <li>undo filter = DateFinished between the dates, no sent-flag
 *       condition (corpus 85436).</li>
 * </ul>
 *
 * <p>Money comes from the engine journal: each exported WO contributes
 * its latest posted, non-reversed {@code workorder_close} entry
 * (WorkOrderService.buildCloseRequest). Completed WOs without a posted
 * close (imported history — kb/13: "No imported AR, AP, GL") carry no
 * engine journal data and are skipped, counted, and reported; nothing
 * is fabricated for them.</p>
 */
@Service
public class InterchangeExportService {

    /** Legacy system codes (external_systems conventions). */
    public static final String QB = "qb";
    public static final String PEACH = "peach";

    /** Legacy tax SPL line name (kb/07-vm-lab.md, corpus). */
    static final String TAX_LINE_NAME = "State Board of Equalization";

    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter IIF_DATE =
            DateTimeFormatter.ofPattern("MM/dd/yy");

    /** Ledger account codes of the close-out groups (AccountMap
     *  defaults; a shop may remap slots, so the code map is read from
     *  ledger_accounts at export time and matched by slot code). */
    private static final String CODE_AR = "1040";
    private static final String CODE_CHECKING = "1000";
    private static final String CODE_LABOR = "3020";
    private static final String CODE_PARTS = "3060";
    private static final String CODE_SUBLET = "3070";
    private static final String CODE_SHOP = "3080";
    private static final String CODE_TAX = "2030";
    private static final String CODE_DISCOUNTS = "3090";
    /** Cancel inside the parts line (legacy: margin+cost combined);
     *  never emitted as own SPL rows. */
    private static final String CODE_COGS = "5010";
    private static final String CODE_INVENTORY = "1200";

    /** One journal transaction's worth of engine data for one WO. */
    public record ExportTx(long workOrderId, String woNumber,
                           LocalDate completedDate, String customerName,
                           String licensePlate, BigDecimal total,
                           String drSlot, BigDecimal labor, BigDecimal parts,
                           BigDecimal sublet, BigDecimal shopSupplies,
                           BigDecimal tax, BigDecimal discount) {
    }

    /** Outcome of one export run. */
    public record ExportOutcome(String system, String fileName,
                                int exported, int skippedWithoutJournal,
                                LocalDate from, LocalDate to) {
    }

    /** rptSentToQB / rptSentToPeach row ("Data Sent to ..."):
     *  WorkorderID / Finished / Customer + Labor/Parts/Sublet/SS Sell
     *  (tblTempQBTotals columns, corpus 53300s). */
    public record SentRow(String woNumber, LocalDate finishedDate,
                          String customer, BigDecimal laborSell,
                          BigDecimal partsSell, BigDecimal subletSell,
                          BigDecimal ssSell, BigDecimal total) {
    }

    private final DataSource ds;
    private final ShopContext shop;
    private final Path exportsDir;

    @org.springframework.beans.factory.annotation.Autowired
    public InterchangeExportService(DataSource ds, ShopContext shop) {
        this(ds, shop, Path.of("exports"));
    }

    InterchangeExportService(DataSource ds, ShopContext shop,
                             Path exportsDir) {
        this.ds = ds;
        this.shop = shop;
        this.exportsDir = exportsDir;
    }

    // ------------------------------------------------------------------
    // export
    // ------------------------------------------------------------------

    /**
     * Run one export: select the WOs, build the interchange file from
     * engine journal data, write it under the exports directory and
     * mark the WOs sent — audited. The file write happens before the
     * mark transaction commits, so a rolled-back mark can never claim
     * a file that was not written (an orphan file is harmless). Fail
     * closed: an empty selection or a missing QB account mapping
     * writes nothing.
     */
    public ExportOutcome export(String system, LocalDate from, LocalDate to,
                                boolean includePreviouslySent,
                                boolean includeUnpaidAr, long userId)
            throws IOException {
        requireSystem(system);
        LocalDate[] range = requireRange(from, to);
        from = range[0];
        to = range[1];
        try (Connection conn = ds.getConnection()) {
            List<ExportTx> txs = new ArrayList<>();
            List<Long> woIds = new ArrayList<>();
            int skipped = 0;
            for (Map<String, Object> wo : candidates(conn, system, from, to,
                    includePreviouslySent, includeUnpaidAr)) {
                ExportTx tx = buildTx(conn, wo);
                if (tx == null) {
                    skipped++;
                    continue;
                }
                txs.add(tx);
                woIds.add(((Number) wo.get("work_order_id")).longValue());
            }
            if (txs.isEmpty()) {
                throw new ErrsException.State(
                        "No work orders match the selected range"
                        + (skipped > 0
                                ? " (" + skipped + " finished work order"
                                + (skipped == 1 ? "" : "s")
                                + " have no posted journal entry)."
                                : "."));
            }
            if (QB.equals(system)) {
                requireQbAccounts(conn, txs);
            }
            String stamp = STAMP.format(java.time.LocalDateTime.now());
            String fileName = fileName(system, stamp);
            String body = QB.equals(system)
                    ? QbIif.write(txs, qbLabels(conn, shop.shopId()),
                            LocalDate.now())
                    : PeachtreeTsv.write(txs);
            Files.createDirectories(exportsDir);
            Path out = exportsDir.resolve(fileName);
            Files.writeString(out, body, StandardCharsets.UTF_8);
            markSent(conn, system, woIds, userId, fileName, from, to);
            return new ExportOutcome(system, fileName, txs.size(), skipped,
                    from, to);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("export failed", e);
        }
    }

    /** Undo (frmQBUnckeck): clear the sent flag of every marked WO
     *  whose finish date falls in the range — the legacy filter has
     *  no sent-flag condition (corpus 85436). Audited; 0 is a legal
     *  no-op (legacy live run was a zero-write confirmation). */
    public int undo(String system, LocalDate from, LocalDate to,
                    long userId) {
        requireSystem(system);
        LocalDate[] range = requireRange(from, to);
        try (Connection conn = ds.getConnection()) {
            return new EngineDb(ds).inTx(c -> {
                List<Long> ids = EngineDb.queryList(c,
                        "SELECT m.mark_id FROM export_marks m"
                        + " JOIN work_orders w ON w.work_order_id ="
                        + " m.work_order_id AND w.shop_id = m.shop_id"
                        + " WHERE m.shop_id = ? AND m.system_code = ?"
                        + " AND m.undone_at IS NULL"
                        + " AND w.deleted_at IS NULL"
                        + " AND w.completed_at IS NOT NULL"
                        + " AND DATE(w.completed_at) BETWEEN ? AND ?",
                        rs -> rs.getLong(1), shop.shopId(), system,
                        range[0], range[1]);
                List<String> undone = new ArrayList<>();
                for (Long id : ids) {
                    EngineDb.exec(c, "UPDATE export_marks SET undone_at ="
                            + " CURRENT_TIMESTAMP(6), undone_by = ?"
                            + " WHERE mark_id = ? AND shop_id = ?",
                            userId, id, shop.shopId());
                    String wo = EngineDb.querySingle(c,
                            "SELECT w.work_order_number FROM export_marks m"
                            + " JOIN work_orders w ON w.work_order_id ="
                            + " m.work_order_id WHERE m.mark_id = ?",
                            rs -> rs.getString(1), id);
                    undone.add(wo);
                }
                EngineAudit.detail(c, exportAction(system) + "_UNDO",
                        "shop/" + shop.shopId(),
                        "range=" + range[0] + ".." + range[1],
                        "un-checked=" + undone);
                return ids.size();
            });
        } catch (SQLException e) {
            throw new ErrsException.Invariant("un-check failed", e);
        }
    }

    /** rptSentToQB / rptSentToPeach listing: the currently-marked WOs
     *  with their engine journal group totals. */
    public List<SentRow> sentRows(String system) {
        requireSystem(system);
        try (Connection conn = ds.getConnection()) {
            List<Map<String, Object>> rows = EngineDb.queryList(conn,
                    "SELECT w.work_order_id, w.work_order_number,"
                    + " w.completed_at,"
                    + " COALESCE(NULLIF(c.company_name, ''),"
                    + " TRIM(CONCAT(COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, '')))) AS customer,"
                    + " a.license_plate"
                    + " FROM export_marks m"
                    + " JOIN work_orders w ON w.work_order_id ="
                    + " m.work_order_id AND w.shop_id = m.shop_id"
                    + " JOIN customers c ON c.customer_id = w.customer_id"
                    + " LEFT JOIN assets a ON a.asset_id = w.asset_id"
                    + " WHERE m.shop_id = ? AND m.system_code = ?"
                    + " AND m.undone_at IS NULL AND w.deleted_at IS NULL"
                    + " ORDER BY w.work_order_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("work_order_id", rs.getLong(1));
                        m.put("work_order_number", rs.getString(2));
                        m.put("completed_at", rs.getTimestamp(3));
                        m.put("customer", rs.getString(4));
                        m.put("license_plate", rs.getString(5));
                        return m;
                    }, shop.shopId(), system);
            List<SentRow> out = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                ExportTx tx = buildTx(conn, row);
                if (tx == null) continue;
                out.add(new SentRow(tx.woNumber(), tx.completedDate(),
                        tx.customerName(), tx.labor(), tx.parts(),
                        tx.sublet(), tx.shopSupplies(), tx.total()));
            }
            return out;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("sent listing failed", e);
        }
    }

    /** The exported file for one run, if still on disk (download
     *  surface). Names are validated against the directory listing —
     *  no traversal, no absolute paths. */
    public Path exportFile(String fileName) {
        if (fileName == null || !fileName.matches("[A-Za-z0-9._-]+")) {
            throw new ErrsException.Validation("Unknown export file.");
        }
        Path resolved = exportsDir.resolve(fileName).normalize();
        if (!resolved.startsWith(exportsDir.normalize())
                || !Files.isRegularFile(resolved)) {
            throw new ErrsException.NotFound(
                    "Export file no longer available: " + fileName);
        }
        return resolved;
    }

    /** Recent interchange files of one system, newest first (cap 20).
     *  Listing only; download re-validates the name. */
    public List<String> recentFiles(String system) {
        requireSystem(system);
        String prefix = QB.equals(system) ? "QBExport-" : "PeachExport-";
        if (!Files.isDirectory(exportsDir)) return List.of();
        try (var files = Files.list(exportsDir)) {
            return files.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith(prefix))
                    .sorted(java.util.Comparator.reverseOrder())
                    .limit(20)
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    // ------------------------------------------------------------------
    // selection + journal grouping
    // ------------------------------------------------------------------

    /**
     * Legacy export set (corpus 84926 + the UnPaid-AR rule from the
     * live run): finished WOs of the shop whose completion date is in
     * the range; already-sent rows only with Include Previously Sent;
     * unpaid-AR rows only with Include UnPaid AR (the base set
     * excludes them — live WO 17948 evidence).
     */
    private List<Map<String, Object>> candidates(Connection conn,
                                                 String system,
                                                 LocalDate from,
                                                 LocalDate to,
                                                 boolean includePreviouslySent,
                                                 boolean includeUnpaidAr)
            throws SQLException {
        String markExists = " EXISTS (SELECT 1 FROM export_marks m WHERE"
                + " m.shop_id = w.shop_id AND m.work_order_id ="
                + " w.work_order_id AND m.system_code = '" + system
                + "' AND m.undone_at IS NULL)";
        String unpaid = " EXISTS (SELECT 1 FROM invoices i WHERE"
                + " i.shop_id = w.shop_id AND i.work_order_id ="
                + " w.work_order_id AND i.status = 'issued'"
                + " AND i.total_amount > COALESCE((SELECT SUM(a.amount)"
                + " FROM customer_payment_allocations a WHERE"
                + " a.invoice_id = i.invoice_id), 0))";
        StringBuilder sql = new StringBuilder(
                "SELECT w.work_order_id, w.work_order_number,"
                + " w.completed_at,"
                + " COALESCE(NULLIF(c.company_name, ''),"
                + " TRIM(CONCAT(COALESCE(c.first_name, ''), ' ',"
                + " COALESCE(c.last_name, '')))) AS customer,"
                + " a.license_plate"
                + " FROM work_orders w"
                + " JOIN customers c ON c.customer_id = w.customer_id"
                + " LEFT JOIN assets a ON a.asset_id = w.asset_id"
                + " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                + " AND w.completed_at IS NOT NULL"
                + " AND DATE(w.completed_at) BETWEEN ? AND ?"
                + " AND w.status IN ('invoiced', 'completed', 'closed')");
        if (!includePreviouslySent) {
            sql.append(" AND NOT ").append(markExists);
        }
        if (!includeUnpaidAr) {
            sql.append(" AND NOT ").append(unpaid);
        }
        sql.append(" ORDER BY w.work_order_number");
        return EngineDb.queryList(conn, sql.toString(), rs -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("work_order_id", rs.getLong(1));
            m.put("work_order_number", rs.getString(2));
            m.put("completed_at", rs.getTimestamp(3));
            m.put("customer", rs.getString(4));
            m.put("license_plate", rs.getString(5));
            return m;
        }, shop.shopId(), from, to);
    }

    /**
     * Build one WO's transaction from its latest posted, non-reversed
     * {@code workorder_close} journal entry. Null when the WO has no
     * engine journal data (imported history) — never fabricated.
     */
    private ExportTx buildTx(Connection conn, Map<String, Object> wo)
            throws SQLException {
        String woNumber = (String) wo.get("work_order_number");
        Long entryId = EngineDb.querySingle(conn,
                "SELECT e.journal_entry_id FROM journal_entries e"
                + " WHERE e.shop_id = ? AND e.source_kind ="
                + " 'workorder_close' AND e.status = 'posted'"
                + " AND e.reverses_journal_entry_id IS NULL"
                + " AND NOT EXISTS (SELECT 1 FROM journal_entries r WHERE"
                + " r.reverses_journal_entry_id = e.journal_entry_id)"
                + " AND (e.source_reference = ? OR e.source_reference"
                + " LIKE CONCAT(?, ':close%') ESCAPE '!')"
                + " ORDER BY e.entry_date DESC, e.journal_entry_id DESC"
                + " LIMIT 1",
                rs -> rs.getLong(1), shop.shopId(), woNumber, woNumber);
        if (entryId == null) return null;
        Map<String, BigDecimal> byCode = new LinkedHashMap<>();
        EngineDb.queryList(conn,
                "SELECT la.account_code, l.debit, l.credit"
                + " FROM journal_lines l JOIN ledger_accounts la ON"
                + " la.ledger_account_id = l.ledger_account_id"
                + " WHERE l.journal_entry_id = ? ORDER BY l.line_number",
                rs -> {
                    byCode.merge(rs.getString(1),
                            rs.getBigDecimal(2).add(rs.getBigDecimal(3)),
                            BigDecimal::add);
                    return null;
                }, entryId);
        // Debit side: the AR/Checking line carries the WO total (the
        // TRNS amount). COGS + inventory cancel inside the parts line;
        // discounts is a debit-side contra row.
        BigDecimal ar = byCode.getOrDefault(CODE_AR, BigDecimal.ZERO);
        BigDecimal checking =
                byCode.getOrDefault(CODE_CHECKING, BigDecimal.ZERO);
        BigDecimal total = ar.add(checking);
        String drSlot = checking.signum() != 0 ? "checking" : "ar";
        java.time.LocalDate completed = ((java.sql.Timestamp)
                wo.get("completed_at")).toLocalDateTime().toLocalDate();
        return new ExportTx(
                ((Number) wo.get("work_order_id")).longValue(), woNumber,
                completed,
                (String) wo.get("customer"),
                (String) wo.get("license_plate"), total, drSlot,
                group(byCode, CODE_LABOR), group(byCode, CODE_PARTS),
                group(byCode, CODE_SUBLET), group(byCode, CODE_SHOP),
                group(byCode, CODE_TAX), group(byCode, CODE_DISCOUNTS));
    }

    /** Absolute credit-side amount of one account group. */
    private static BigDecimal group(Map<String, BigDecimal> byCode,
                                    String code) {
        return byCode.getOrDefault(code, BigDecimal.ZERO).abs();
    }

    // ------------------------------------------------------------------
    // QB account mappings (tblMCIInterface parity via the interfaces
    // preferences tab) + the legacy setup guard
    // ------------------------------------------------------------------

    /** Slot -> interfaces-tab preference key (legacy tblMCIInterface
     *  QB* columns; kb/03-db-schema-raw.sql:669). */
    static String qbPrefKey(String slot) {
        return switch (slot) {
            case "ar" -> "qbAccountsReceivable";
            case "checking" -> "qbChecking";
            case "labor" -> "qbLaborIncome";
            case "parts" -> "qbInventoryIncome";
            case "sublet" -> "qbSubletIncome";
            case "shop" -> "qbShopIncome";
            case "tax" -> "qbTaxesPaid";
            default -> "qbOtherIncome";
        };
    }

    /** Legacy guard (corpus 76500s): the QB accounts must be set up
     *  in Company Information before the export runs. Fail closed
     *  when any mapping the file needs is blank. */
    private void requireQbAccounts(Connection conn, List<ExportTx> txs)
            throws SQLException {
        Map<String, String> values =
                ShopPreferences.read(conn, shop.shopId(), false).values();
        List<String> missing = new ArrayList<>();
        for (ExportTx tx : txs) {
            for (String slot : slotsUsed(tx)) {
                String key = qbPrefKey(slot);
                String v = values.get(key);
                if ((v == null || v.isBlank()) && !missing.contains(key)) {
                    missing.add(key);
                }
            }
        }
        if (!missing.isEmpty()) {
            throw new ErrsException.Validation(
                    "You must first setup the QB accounts in your company"
                    + " Information before you can export your data to QB."
                    + " Missing: " + String.join(", ", missing) + ".");
        }
    }

    /** The mapping slots one transaction consumes. */
    static List<String> slotsUsed(ExportTx tx) {
        List<String> slots = new ArrayList<>();
        slots.add(tx.drSlot());
        if (tx.parts().signum() != 0) slots.add("parts");
        if (tx.labor().signum() != 0) slots.add("labor");
        if (tx.sublet().signum() != 0) slots.add("sublet");
        if (tx.shopSupplies().signum() != 0) slots.add("shop");
        slots.add("tax"); // legacy emits the tax line even at 0.00
        if (tx.discount().signum() != 0) slots.add("discount");
        return slots;
    }

    /** slot -> QB account label from the shop's interfaces mappings. */
    static Map<String, String> qbLabels(Connection conn, long shopId)
            throws SQLException {
        Map<String, String> values =
                ShopPreferences.read(conn, shopId, false).values();
        Map<String, String> labels = new LinkedHashMap<>();
        for (String slot : List.of("ar", "checking", "labor", "parts",
                "sublet", "shop", "tax", "discount", "other")) {
            String v = values.get(qbPrefKey(slot));
            labels.put(slot, v == null || v.isBlank()
                    ? slot : v.trim());
        }
        return labels;
    }

    // ------------------------------------------------------------------
    // marks + helpers
    // ------------------------------------------------------------------

    /** Mark (or re-mark) the exported WOs sent — one transaction with
     *  the audit row. Re-marking clears the undone stamps (legacy
     *  SentToQB 0 -> 1 again); the unique key keeps it idempotent. */
    private void markSent(Connection conn, String system, List<Long> woIds,
                          long userId, String fileName, LocalDate from,
                          LocalDate to) throws SQLException {
        new EngineDb(ds).inTx(c -> {
            for (Long woId : woIds) {
                Integer existing = EngineDb.querySingle(c,
                        "SELECT mark_id FROM export_marks WHERE shop_id =?"
                        + " AND work_order_id = ? AND system_code = ?",
                        rs -> rs.getInt(1), shop.shopId(), woId, system);
                if (existing != null) {
                    EngineDb.exec(c, "UPDATE export_marks SET exported_at ="
                            + " CURRENT_TIMESTAMP(6), exported_by = ?,"
                            + " undone_at = NULL, undone_by = NULL"
                            + " WHERE mark_id = ?", userId, existing);
                } else {
                    EngineDb.exec(c, "INSERT INTO export_marks (shop_id,"
                            + " work_order_id, system_code, exported_at,"
                            + " exported_by) VALUES (?, ?, ?,"
                            + " CURRENT_TIMESTAMP(6), ?)",
                            shop.shopId(), woId, system, userId);
                }
            }
            EngineAudit.detail(c, exportAction(system),
                    "shop/" + shop.shopId(),
                    "range=" + from + ".." + to,
                    "exported=" + woIds.size() + "; file=" + fileName);
            return null;
        });
    }

    private static String exportAction(String system) {
        return QB.equals(system) ? "QB_EXPORT" : "PEACH_EXPORT";
    }

    static String fileName(String system, String stamp) {
        return (QB.equals(system) ? "QBExport-" : "PeachExport-") + stamp
                + (QB.equals(system) ? ".iif" : ".txt");
    }

    private static void requireSystem(String system) {
        if (!QB.equals(system) && !PEACH.equals(system)) {
            throw new ErrsException.Validation("Unknown export system.");
        }
    }

    /** Legacy date-range contract: both dates required (the form
     *  defaults to today), Beginning not after Ending. */
    static LocalDate[] requireRange(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            LocalDate today = LocalDate.now();
            return new LocalDate[] {
                    from == null ? today : from, to == null ? today : to };
        }
        if (from.isAfter(to)) {
            throw new ErrsException.Validation(
                    "The Beginning date must not be after the Ending"
                    + " date.");
        }
        return new LocalDate[] {from, to};
    }

    /** Money display for the IIF/TSV bodies (scale 2, HALF_UP). */
    static String money(BigDecimal v) {
        return Money.round2(v).toPlainString();
    }

    /** Sanitize a text field for tab-delimited output. */
    static String text(String s) {
        return s == null ? "" : s.replace("\t", " ").replace("\r", " ")
                .replace("\n", " ").trim();
    }
}