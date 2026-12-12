package net.errs.engine.gl;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineDb.RowMapper;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;

/**
 * Double-entry journal posting with the corrected posting safeguards
 * (errs_db_2_0 design doc "unresolved" items 1–2, kb/08 §5):
 *
 * <ul>
 *   <li>every entry has >= 2 lines, each line strictly one side
 *       (Dr XOR Cr, matching ck_journal_line_sides), sum(Dr)==sum(Cr)
 *       verified in Java BEFORE insert; violation => Invariant, rollback;</li>
 *   <li>entry numbers keep the legacy readable shape YYMMDD+sequence but
 *       the per-day sequence is taken under a locking read (FOR UPDATE),
 *       so concurrent posters serialize instead of re-issuing numbers —
 *       fixes the legacy collision defect (kb/08 §5.2);</li>
 *   <li>idempotency: (shop_id, source_kind, source_reference) must be
 *       unique among entries — replaying a posted event raises
 *       {@link ErrsException.Duplicate} instead of double-posting
 *       (requires migration 0002_engine_safeguards.sql);</li>
 *   <li>posted entries are immutable; corrections are reversal entries
 *       ({@link #reverse}) linked via reverses_journal_entry_id.</li>
 * </ul>
 */
public final class JournalPoster {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyMMdd");
    private static final int MAX_NUMBER_RETRIES = 5;

    /** One journal line: exactly one of debit/credit must be > 0. */
    public record Line(long ledgerAccountId, BigDecimal debit, BigDecimal credit,
                       String description) {
        public static Line dr(long account, BigDecimal amount, String desc) {
            return new Line(account, amount, BigDecimal.ZERO, desc);
        }
        public static Line cr(long account, BigDecimal amount, String desc) {
            return new Line(account, BigDecimal.ZERO, amount, desc);
        }
    }

    /** A journal entry to post. */
    public record Request(LocalDate entryDate, String sourceKind,
                          String sourceReference, String description,
                          List<Line> lines) {
        public Request {
            if (entryDate == null) {
                throw new ErrsException.Validation("entry date required");
            }
            if (sourceKind == null || sourceKind.isBlank()) {
                throw new ErrsException.Validation("source kind required");
            }
            if (lines == null || lines.size() < 2) {
                throw new ErrsException.Validation(
                        "journal entry requires at least two lines");
            }
        }
    }

    private final EngineDb db;
    private final long shopId;

    public JournalPoster(EngineDb db, long shopId) {
        this.db = db;
        this.shopId = shopId;
    }

    /**
     * Post a balanced entry inside the caller's transaction.
     * @return journal_entry_id
     */
    public long post(Connection conn, Request request) throws SQLException {
        validateLines(request.lines());
        // Serialize entry allocation per shop+day with a session advisory
        // lock: the MAX..FOR UPDATE sequence query takes gap locks that
        // deadlock under concurrent posting (retries alone exhaust under a
        // deadlock storm). With the lock held across sequence+insert, no
        // cross-transaction contention on journal_entries remains.
        String lockName = "errs-gl-" + shopId + "-" + DAY.format(
                request.entryDate());
        boolean locked = false;
        try {
            if ("H2".equals(conn.getMetaData().getDatabaseProductName())) {
                EngineDb.querySingle(conn, "SELECT shop_id FROM shops WHERE shop_id=? FOR UPDATE",
                        rs -> rs.getLong(1), shopId);
            } else {
                Integer got = EngineDb.querySingle(conn, "SELECT GET_LOCK(?, 15)",
                        rs -> rs.getInt(1), lockName);
                if (got == null || got != 1) {
                    throw new ErrsException.Invariant(
                            "could not acquire journal lock " + lockName);
                }
                locked = true;
            }
            Long existing = EngineDb.querySingle(conn,
                    "SELECT journal_entry_id FROM journal_entries"
                    + " WHERE shop_id = ? AND source_kind = ?"
                    + " AND (source_reference = ? OR (source_reference IS"
                    + " NULL AND ? IS NULL))",
                    rs -> rs.getLong(1), shopId, request.sourceKind(),
                    request.sourceReference(), request.sourceReference());
            if (existing != null) {
                throw new ErrsException.Duplicate(
                        "already posted: " + request.sourceKind() + "/"
                        + request.sourceReference() + " (entry " + existing
                        + ")");
            }
            long entryId = insertEntry(conn, request, null);
            insertLines(conn, entryId, request.lines());
            return entryId;
        } finally {
            if (locked) {
                EngineDb.querySingle(conn, "SELECT RELEASE_LOCK(?)",
                        rs -> rs.getInt(1), lockName);
            }
        }
    }

    /**
     * Create a reversal entry (flipped lines, linked to the original).
     * The original is NOT modified (immutability).
     * @return journal_entry_id of the reversal
     */
    public long reverse(Connection conn, long originalEntryId, LocalDate reversalDate,
                        String reason) throws SQLException {
        var orig = EngineDb.querySingle(conn,
                "SELECT source_kind, source_reference, status"
                + " FROM journal_entries WHERE journal_entry_id = ?",
                rs -> new Object[]{rs.getString("source_kind"),
                        rs.getString("source_reference"), rs.getString("status")},
                originalEntryId);
        if (orig == null) {
            throw new ErrsException.Validation(
                    "journal entry not found: " + originalEntryId);
        }
        if (!"posted".equals(orig[2])) {
            throw new ErrsException.State(
                    "cannot reverse a non-posted entry " + originalEntryId);
        }
        Long already = EngineDb.querySingle(conn,
                "SELECT journal_entry_id FROM journal_entries"
                + " WHERE reverses_journal_entry_id = ?",
                rs -> rs.getLong(1), originalEntryId);
        if (already != null) {
            throw new ErrsException.Duplicate(
                    "entry " + originalEntryId + " already reversed (entry "
                    + already + ")");
        }
        List<Line> flipped = new ArrayList<>(EngineDb.queryList(conn,
                "SELECT ledger_account_id, debit, credit, description"
                + " FROM journal_lines WHERE journal_entry_id = ?"
                + " ORDER BY line_number",
                (RowMapper<Line>) rs -> new Line(
                        rs.getLong("ledger_account_id"),
                        rs.getBigDecimal("credit"),   // flip sides
                        rs.getBigDecimal("debit"),
                        rs.getString("description")),
                originalEntryId));
        Request rev = new Request(reversalDate, (String) orig[0],
                "REVERSAL-OF-" + originalEntryId,
                "Reversal of entry " + originalEntryId + ": " + reason,
                flipped);
        long revId = insertEntry(conn, rev, originalEntryId);
        insertLines(conn, revId, flipped);
        EngineDb.exec(conn,
                "INSERT INTO audit_events (entity_type, entity_id, action, origin)"
                + " VALUES ('journal_entry', ?, 'reverse', 'errs')",
                originalEntryId);
        return revId;
    }

    private long insertEntry(Connection conn, Request r, Long reversesId) {
        for (int attempt = 1; ; attempt++) {
            try {
                // sequence query INSIDE the try: its FOR UPDATE gap lock can
                // itself deadlock (1213) or time out (1205) under concurrent
                // posting — those are retryable, not invariant violations
                String entryNumber = nextEntryNumber(conn, r.entryDate());
                return insertEntryBound(conn, r, reversesId, entryNumber);
            } catch (SQLException e) {
                if (isRetryable(e) && attempt < MAX_NUMBER_RETRIES) {
                    // concurrent poster won the race: re-check idempotency
                    // (a 1062 may be a same-source concurrent post, whose
                    // correct outcome is Duplicate), then recompute+retry
                    try {
                        Long existing = EngineDb.querySingle(conn,
                                "SELECT journal_entry_id"
                                + " FROM journal_entries"
                                + " WHERE shop_id = ? AND source_kind = ?"
                                + " AND (source_reference = ?"
                                + " OR (source_reference IS NULL AND"
                                + " ? IS NULL))",
                                rs -> rs.getLong(1), shopId, r.sourceKind(),
                                r.sourceReference(), r.sourceReference());
                        if (existing != null) {
                            throw new ErrsException.Duplicate(
                                    "already posted: " + r.sourceKind()
                                    + "/" + r.sourceReference() + " (entry "
                                    + existing + ")");
                        }
                    } catch (SQLException se) {
                        throw new ErrsException.Invariant(
                                "replay idempotency recheck failed", se);
                    }
                    continue;
                }
                throw new ErrsException.Invariant("journal insert failed", e);
            }
        }
    }

    private long insertEntryBound(Connection conn, Request r, Long reversesId,
                                  String entryNumber) throws SQLException {
        try (var ps = conn.prepareStatement(
                "INSERT INTO journal_entries (shop_id, entry_number,"
                + " entry_date, description, source_kind, source_reference,"
                + " status, posted_at, reverses_journal_entry_id)"
                + " VALUES (?, ?, ?, ?, ?, ?, 'posted',"
                + " CURRENT_TIMESTAMP(6), ?)",
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, shopId);
            ps.setString(2, entryNumber);
            ps.setDate(3, java.sql.Date.valueOf(r.entryDate()));
            ps.setString(4, r.description());
            ps.setString(5, r.sourceKind());
            ps.setString(6, r.sourceReference());
            if (reversesId == null) ps.setNull(7, java.sql.Types.BIGINT);
            else ps.setLong(7, reversesId);
            ps.executeUpdate();
            try (var rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getLong(1);
                throw new ErrsException.Invariant("journal insert: no key");
            }
        }
    }

    private void insertLines(Connection conn, long entryId, List<Line> lines) {
        try (var ps = conn.prepareStatement(
                "INSERT INTO journal_lines (journal_entry_id, line_number,"
                + " ledger_account_id, debit, credit, description)"
                + " VALUES (?, ?, ?, ?, ?, ?)")) {
            int lineNo = 0;
            for (Line l : lines) {
                ps.setLong(1, entryId);
                ps.setInt(2, ++lineNo);
                ps.setLong(3, l.ledgerAccountId());
                ps.setBigDecimal(4, Money.nz(l.debit()));
                ps.setBigDecimal(5, Money.nz(l.credit()));
                ps.setString(6, l.description());
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (SQLException e) {
            throw new ErrsException.Invariant("journal line insert failed", e);
        }
    }

    private void validateLines(List<Line> lines) {
        BigDecimal dr = BigDecimal.ZERO;
        BigDecimal cr = BigDecimal.ZERO;
        for (Line l : lines) {
            BigDecimal d = Money.nz(l.debit());
            BigDecimal c = Money.nz(l.credit());
            if (d.signum() < 0 || c.signum() < 0) {
                throw new ErrsException.Invariant("negative line amount");
            }
            if (d.signum() > 0 && c.signum() > 0) {
                throw new ErrsException.Invariant(
                        "line has both debit and credit (ck_journal_line_sides)");
            }
            if (d.signum() == 0 && c.signum() == 0) {
                throw new ErrsException.Invariant(
                        "zero-amount line (legacy defect class kb/08 §5.3"
                        + " — not reproduced)");
            }
            dr = dr.add(d);
            cr = cr.add(c);
        }
        if (dr.compareTo(cr) != 0) {
            throw new ErrsException.Invariant(
                    "unbalanced entry: Dr " + dr + " != Cr " + cr);
        }
    }

    /**
     * Per-day sequence under a locking read: SELECT ... FOR UPDATE takes
     * InnoDB gap locks on uq_journal_number, serializing concurrent
     * generators for the same day. Deterministic and collision-free.
     */
    private String nextEntryNumber(Connection conn, LocalDate date)
            throws SQLException {
        String prefix = DAY.format(date);
        // H2 has no gap lock for the first entry of a day. Serialize on the shop.
        boolean embedded = "H2".equals(conn.getMetaData().getDatabaseProductName());
        if (embedded) {
            EngineDb.querySingle(conn, "SELECT shop_id FROM shops WHERE shop_id=? FOR UPDATE",
                    rs -> rs.getLong(1), shopId);
        }
        Long max = EngineDb.querySingle(conn, embedded
                ? "SELECT MAX(CAST(SUBSTRING(entry_number, 7) AS BIGINT)) FROM journal_entries"
                    + " WHERE shop_id = ? AND entry_number LIKE CONCAT(?, '%')"
                : "SELECT MAX(CAST(SUBSTRING(entry_number, 7) AS UNSIGNED))"
                + " FROM journal_entries WHERE shop_id = ?"
                + " AND entry_number LIKE CONCAT(?, '%') FOR UPDATE",
                rs -> rs.getLong(1), shopId, prefix);
        long next = (max == null ? 0 : max) + 1;
        return prefix + String.format("%04d", next);
    }

    private static boolean isRetryable(SQLException e) {
        // 1062 duplicate key, 1169 duplicate unique, 1213 deadlock,
        // 1205 lock wait timeout — all safe to recompute and retry
        int code = e.getErrorCode();
        return code == 1062 || code == 1169 || code == 1213 || code == 1205;
    }
}
