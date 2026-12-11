package net.errs.internal.reports.gl;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Trial Balance report: legacy rptGLTrialBalance and its
 * consolidated rollup variant rptGLTrialBalanceAccountRollup (report
 * matrix route summary: gl-trial-balance consolidates the two legacy
 * names, GL category).
 *
 * <p>Debit/credit balances per account for the date range, computed by
 * the engine's trial balance (closing service). {@code rollup} filter:
 * {@code detail} (default; one row per account — legacy
 * rptGLTrialBalance), {@code parent} (child account balances rolled
 * into their parent account via ledger_accounts.parent_account_id —
 * legacy rptGLTrialBalanceAccountRollup) or {@code type} (balances
 * rolled into account_type groups). Invalid rollup values raise
 * Validation (400). Rollups re-aggregate the engine's per-account
 * output; no accounting is recomputed outside the engine.
 */
@Component
public class GlTrialBalanceReport implements ReportFamily {

    private final ReportService reports;

    public GlTrialBalanceReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-trial-balance";
    }

    @Override
    public String reportName() {
        return "GL Trial Balance";
    }

    @Override
    public String category() {
        return "GL";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("accountCode", "Account Code"),
                ReportService.Column.text("accountName", "Account Name"),
                ReportService.Column.money("debit", "Debit"),
                ReportService.Column.money("credit", "Credit")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        String rollup = rollupFilter(params);
        java.time.LocalDate from = params.from() != null
                ? params.from() : java.time.LocalDate.of(1900, 1, 1);
        java.time.LocalDate to = params.to() != null
                ? params.to() : java.time.LocalDate.now();

        var trialBalance = reports.engines().engine().closing().trialBalance(
                from, to, false);

        if ("detail".equals(rollup)) {
            List<Map<String, Object>> rows = new ArrayList<>();
            BigDecimal debit = BigDecimal.ZERO, credit = BigDecimal.ZERO;
            for (var tot : trialBalance) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("accountCode", tot.accountCode());
                row.put("accountName", tot.accountName());
                row.put("debit", Money.round2(tot.debit()));
                row.put("credit", Money.round2(tot.credit()));
                rows.add(row);
                debit = debit.add(Money.round2(tot.debit()));
                credit = credit.add(Money.round2(tot.credit()));
            }
            Map<String, Object> totals = new LinkedHashMap<>();
            totals.put("debit", debit.setScale(2, Money.ROUNDING));
            totals.put("credit", credit.setScale(2, Money.ROUNDING));
            return new ReportService.ReportResult(rows, totals, rows.size(),
                    0, rows.size(), Map.of());
        }

        // Rollup variants: map accounts to their rollup key, then
        // re-aggregate the engine's per-account totals.
        List<Map<String, Object>> acctRows =
                reports.engines().engine().readTx(conn ->
                        EngineDb.queryList(conn,
                                "SELECT a.ledger_account_id,"
                                + " a.account_code, a.name, a.account_type,"
                                + " a.parent_account_id"
                                + " FROM ledger_accounts a"
                                + " WHERE a.shop_id = ?",
                                rs -> {
                                    Map<String, Object> m =
                                            new LinkedHashMap<>();
                                    m.put("id", rs.getLong(1));
                                    m.put("code", rs.getString(2));
                                    m.put("name", rs.getString(3));
                                    m.put("type", rs.getString(4));
                                    long parent = rs.getLong(5);
                                    m.put("parent", rs.wasNull()
                                            ? 0 : parent);
                                    return m;
                                },
                                reports.engines().engine().config()
                                        .shopId()));
        Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> m : acctRows) {
            byId.put(((Number) m.get("id")).longValue(), m);
        }

        Map<String, BigDecimal[]> sums = new LinkedHashMap<>();
        for (var tot : trialBalance) {
            Map<String, Object> acct = byId.get(tot.ledgerAccountId());
            String key;
            if ("parent".equals(rollup)) {
                long parent = acct == null ? 0
                        : ((Number) acct.get("parent")).longValue();
                key = parent != 0 ? "P" + parent
                        : "A" + tot.ledgerAccountId();
            } else {
                String type = acct == null ? ""
                        : String.valueOf(acct.get("type"));
                key = "T:" + type;
            }
            BigDecimal[] acc = sums.computeIfAbsent(key,
                    k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            acc[0] = acc[0].add(Money.nz(tot.debit()));
            acc[1] = acc[1].add(Money.nz(tot.credit()));
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal debit = BigDecimal.ZERO, credit = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal[]> e : sums.entrySet()) {
            String key = e.getKey();
            String code, name;
            if (key.startsWith("P")) {
                Map<String, Object> parent =
                        byId.get(Long.parseLong(key.substring(1)));
                code = parent == null ? key : String.valueOf(parent.get("code"));
                name = parent == null ? key : String.valueOf(parent.get("name"));
            } else if (key.startsWith("A")) {
                Map<String, Object> acct =
                        byId.get(Long.parseLong(key.substring(1)));
                code = acct == null ? key
                        : String.valueOf(acct.get("code"));
                name = acct == null ? key : String.valueOf(acct.get("name"));
            } else {
                code = key.substring(2);
                name = key.substring(2);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("accountCode", code);
            row.put("accountName", name);
            row.put("debit", e.getValue()[0].setScale(2, Money.ROUNDING));
            row.put("credit", e.getValue()[1].setScale(2, Money.ROUNDING));
            rows.add(row);
            debit = debit.add(e.getValue()[0]);
            credit = credit.add(e.getValue()[1]);
        }
        rows.sort((a, b) -> String.valueOf(a.get("accountCode"))
                .compareTo(String.valueOf(b.get("accountCode"))));

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("debit", debit.setScale(2, Money.ROUNDING));
        totals.put("credit", credit.setScale(2, Money.ROUNDING));
        return new ReportService.ReportResult(rows, totals, rows.size(),
                0, rows.size(), Map.of());
    }

    private String rollupFilter(ReportService.ReportParams params) {
        Object v = params.filters().get("rollup");
        if (v == null || v.toString().isBlank()) return "detail";
        String s = v.toString().trim();
        for (String allowed : new String[]{"detail", "parent", "type"}) {
            if (allowed.equalsIgnoreCase(s)) return allowed;
        }
        throw new ErrsException.Validation(
                "invalid filter value: " + v);
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLTrialBalance",
                "rptGLTrialBalanceAccountRollup");
    }
}