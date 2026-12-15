package net.errs.engine.closing;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineDb.RowMapper;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;

/**
 * Daily closing and financial reconciliation (kb/08 §8, corpus-decoded
 * legacy model; ERRS implementation derives everything from posted data —
 * no runtime temp-table staging like legacy tblTempDailyClosing).
 *
 * <p>Invariants enforced/reported:
 * <ul>
 *   <li>global Dr == Cr across journal_lines for the period (legacy: 96
 *       unbalanced historical batches — ERRS makes imbalance impossible
 *       at post time; this is the detection net for imported data);</li>
 *   <li>per-account totals for the trial-balance style report;</li>
 *   <li>AR/AP movement summary per day.</li>
 * </ul>
 */
public final class DailyClosingService {

    /** One day's closing summary. */
    public record DaySummary(LocalDate date, long woCompletedCount,
                             BigDecimal woCompletedTotal,
                             long invoicesIssued, long paymentsReceived,
                             BigDecimal paymentsTotal,
                             long journalEntriesPosted,
                             BigDecimal journalDebits, BigDecimal journalCredits,
                             boolean balanced) {}

    /** Per-account trial balance line. */
    public record AccountTotal(long ledgerAccountId, String accountCode,
                               String accountName, BigDecimal debit,
                               BigDecimal credit) {}

    private final EngineDb db;
    private final long shopId;

    public DailyClosingService(EngineDb db, long shopId) {
        this.db = db;
        this.shopId = shopId;
    }

    public DaySummary summarize(LocalDate date) {
        return db.inTx(conn -> {
            // Void invoices (reopened WOs) are not completed WOs and
            // must not fund the day's totals — mirrors the
            // invoicesIssued filter below.
            var wo = EngineDb.querySingle(conn,
                    "SELECT COUNT(*), COALESCE(SUM(i.total_amount), 0)"
                    + " FROM invoices i JOIN work_orders w"
                    + " ON w.work_order_id = i.work_order_id"
                    + " WHERE i.shop_id = ? AND DATE(i.issued_on) = ?"
                    + " AND i.status <> 'void'",
                    rs -> new Object[]{rs.getLong(1), rs.getBigDecimal(2)},
                    shopId, java.sql.Date.valueOf(date));
            long woCount = ((Number) wo[0]).longValue();
            BigDecimal woTotal = (BigDecimal) wo[1];
            var inv = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM invoices WHERE shop_id = ?"
                    + " AND DATE(issued_on) = ? AND status <> 'void'",
                    rs -> rs.getLong(1), shopId, java.sql.Date.valueOf(date));
            var pay = EngineDb.querySingle(conn,
                    "SELECT COUNT(*), COALESCE(SUM(amount), 0)"
                    + " FROM customer_payments WHERE shop_id = ?"
                    + " AND DATE(received_at) = ?",
                    rs -> new Object[]{rs.getLong(1), rs.getBigDecimal(2)},
                    shopId, java.sql.Date.valueOf(date));
            var je = EngineDb.querySingle(conn,
                    "SELECT COUNT(DISTINCT e.journal_entry_id),"
                    + " COALESCE(SUM(l.debit), 0), COALESCE(SUM(l.credit), 0)"
                    + " FROM journal_entries e JOIN journal_lines l"
                    + " ON l.journal_entry_id = e.journal_entry_id"
                    + " WHERE e.shop_id = ? AND e.status = 'posted'"
                    + " AND DATE(e.entry_date) = ?",
                    rs -> new Object[]{rs.getLong(1), rs.getBigDecimal(2),
                            rs.getBigDecimal(3)},
                    shopId, java.sql.Date.valueOf(date));
            BigDecimal dr = (BigDecimal) je[1];
            BigDecimal cr = (BigDecimal) je[2];
            return new DaySummary(date, woCount, woTotal,
                    ((Number) inv).longValue(),
                    ((Number) pay[0]).longValue(), (BigDecimal) pay[1],
                    ((Number) je[0]).longValue(), dr, cr,
                    dr.compareTo(cr) == 0);
        });
    }

    /**
     * Trial balance for [from, to] inclusive. @throws ErrsException.Invariant
     * when the period's postings are globally unbalanced (detection net for
     * imported/legacy data; engine-posted data can never trip this).
     */
    public java.util.List<AccountTotal> trialBalance(LocalDate from,
                                                     LocalDate to,
                                                     boolean enforceBalanced) {
        return db.inTx(conn -> {
            var rows = EngineDb.queryList(conn,
                    "SELECT a.ledger_account_id, a.account_code, a.name,"
                    + " COALESCE(SUM(l.debit), 0) d, COALESCE(SUM(l.credit), 0) c"
                    + " FROM journal_lines l"
                    + " JOIN journal_entries e ON e.journal_entry_id = l.journal_entry_id"
                    + " JOIN ledger_accounts a ON a.ledger_account_id = l.ledger_account_id"
                    + " WHERE e.shop_id = ? AND e.status = 'posted'"
                    + " AND e.entry_date BETWEEN ? AND ?"
                    + " GROUP BY a.ledger_account_id, a.account_code, a.name"
                    + " ORDER BY a.account_code",
                    (RowMapper<AccountTotal>) rs -> new AccountTotal(
                            rs.getLong(1), rs.getString(2), rs.getString(3),
                            rs.getBigDecimal("d"), rs.getBigDecimal("c")),
                    shopId, java.sql.Date.valueOf(from),
                    java.sql.Date.valueOf(to));
            BigDecimal dr = BigDecimal.ZERO, cr = BigDecimal.ZERO;
            for (AccountTotal r : rows) {
                dr = dr.add(Money.nz(r.debit()));
                cr = cr.add(Money.nz(r.credit()));
            }
            if (enforceBalanced && dr.compareTo(cr) != 0) {
                throw new ErrsException.Invariant(
                        "period " + from + ".." + to + " unbalanced:"
                        + " Dr " + dr + " != Cr " + cr);
            }
            return rows;
        });
    }

    /** AR/AP movement summary for one day (charges vs applications). */
    public Map<String, BigDecimal> subledgerMovements(LocalDate date) {
        return db.inTx(conn -> {
            Map<String, BigDecimal> out = new LinkedHashMap<>();
            out.put("ar_charges", EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(total_amount), 0) FROM invoices"
                    + " WHERE shop_id = ? AND DATE(issued_on) = ?"
                    + " AND status <> 'void'",
                    rs -> rs.getBigDecimal(1), shopId,
                    java.sql.Date.valueOf(date)));
            out.put("ar_payments", EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(amount), 0) FROM customer_payments"
                    + " WHERE shop_id = ? AND DATE(received_at) = ?",
                    rs -> rs.getBigDecimal(1), shopId,
                    java.sql.Date.valueOf(date)));
            out.put("ap_bills", EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(total_amount), 0) FROM vendor_bills"
                    + " WHERE shop_id = ? AND DATE(bill_date) = ?",
                    rs -> rs.getBigDecimal(1), shopId,
                    java.sql.Date.valueOf(date)));
            out.put("ap_payments", EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(amount), 0) FROM vendor_payments"
                    + " WHERE shop_id = ? AND DATE(paid_at) = ?",
                    rs -> rs.getBigDecimal(1), shopId,
                    java.sql.Date.valueOf(date)));
            return out;
        });
    }
}
