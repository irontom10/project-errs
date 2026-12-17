package net.errs.internal.accounting;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.internal.system.ShopPreferences;
import org.springframework.stereotype.Service;

/** Shop-scoped payment-terms maintenance (legacy frmPaymentTypes /
 *  frmPaymentTypeSub over tblTypeofPayment — PARITY-ACCOUNTING HANDOFF,
 *  round-8 item 4). The legacy table (kb/03-db-schema-raw.sql:1054:
 *  PaymentTermsID, TypeofPayment, DiscountPercent, DiscountDays, Days,
 *  UseWithAR) was deliberately not imported; invoices kept the terms
 *  NAME (kb/13-history-import.md:116,173), and the WO detail terms
 *  select derived its list from DISTINCT invoices.payment_terms.
 *  Migrations are forbidden in this lane, so the maintained list lives
 *  in shop_preferences under {@value #LIST_KEY} as a '|' delimited
 *  code list. UNRESOLVED (no ERRS consumer, no corpus form definition —
 *  reported, not invented): the TypeofPayment display name,
 *  DiscountPercent, DiscountDays, Days and UseWithAR columns.
 *  Read side: WorkOrderViewService.terms() serves the maintained list
 *  and falls back to the invoice-derived terms while the list is
 *  empty, so existing shops keep their current select. */
@Service
public class PaymentTypesService {

    public static final String LIST_KEY = "paymentTermsList";
    /** legacy tblTypeofPayment.PaymentTermsID is Text(50). */
    static final int MAX_CODE = 50;
    /** A generous bound; the WO detail select is 90px wide. */
    static final int MAX_TERMS = 100;

    private final DataSource ds;
    private final long shopId;
    private final EngineDb db;

    public PaymentTypesService(DataSource ds, ShopContext shop) {
        this.ds = ds;
        this.shopId = shop.shopId();
        this.db = new EngineDb(ds);
    }

    /** The maintained list, in maintenance order. Empty until the
     *  shop maintains one (the invoice-derived fallback then rules). */
    public List<String> list() {
        try (Connection conn = ds.getConnection()) {
            return split(ShopPreferences.read(conn, shopId, false)
                    .values().get(LIST_KEY));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("payment terms read failed", e);
        }
    }

    /** Terms seen on the shop's invoices (the pre-maintenance derived
     *  source — kept as the fallback and as the page's reference). */
    public List<String> invoiceTerms() {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    "SELECT DISTINCT payment_terms FROM invoices"
                    + " WHERE shop_id = ? AND payment_terms IS NOT NULL"
                    + " ORDER BY payment_terms",
                    rs -> rs.getString(1), shopId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("invoice terms read failed", e);
        }
    }

    /** Per-code invoice usage counts — the delete-safety reference on
     *  the maintenance page (invoices keep historical values, so a
     *  delete never rewrites history; the count just informs). */
    public Map<String, Long> usage() {
        try (Connection conn = ds.getConnection()) {
            Map<String, Long> counts = new LinkedHashMap<>();
            EngineDb.queryList(conn,
                    "SELECT payment_terms, COUNT(*) FROM invoices"
                    + " WHERE shop_id = ? AND payment_terms IS NOT NULL"
                    + " GROUP BY payment_terms",
                    rs -> {
                        counts.put(rs.getString(1), rs.getLong(2));
                        return 0;
                    }, shopId);
            return counts;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("terms usage read failed", e);
        }
    }

    /** The Invoice-Defaults default-terms code (shop_preferences
     *  paymentTerms) — marked on the page and pre-selected by the WO
     *  detail select. */
    public String defaultCode() {
        try (Connection conn = ds.getConnection()) {
            return ShopPreferences.read(conn, shopId, false)
                    .values().getOrDefault("paymentTerms", "");
        } catch (SQLException e) {
            throw new ErrsException.Invariant("default terms read failed", e);
        }
    }

    /** What the WO detail terms select offers: the maintained list,
     *  or the invoice-derived terms while none is maintained. */
    public List<String> effective() {
        List<String> maintained = list();
        return maintained.isEmpty() ? invoiceTerms() : maintained;
    }

    public void add(String code) {
        mutate(list -> {
            String c = require(code);
            if (list.contains(c)) {
                throw new ErrsException.Validation(
                        "payment term already maintained: " + c);
            }
            if (list.size() >= MAX_TERMS) {
                throw new ErrsException.Validation(
                        "at most " + MAX_TERMS + " payment terms");
            }
            list.add(c);
        });
    }

    /** Rename in place (position preserved). Invoices keep the old
     *  value — historical rows are never rewritten. */
    public void rename(int index, String code) {
        mutate(list -> {
            String c = require(code);
            at(list, index);
            if (list.contains(c)) {
                throw new ErrsException.Validation(
                        "payment term already maintained: " + c);
            }
            list.set(index, c);
        });
    }

    /** Delete-safety: removal only touching the maintained list —
     *  invoice history and the AR/cash "13" semantics are unaffected
     *  (the empty list simply restores the derived fallback). */
    public void remove(int index) {
        mutate(list -> {
            at(list, index);
            list.remove(index);
        });
    }

    private void mutate(java.util.function.Consumer<List<String>> op) {
        db.inTx(conn -> {
            List<String> list = new ArrayList<>(
                    split(ShopPreferences.read(conn, shopId, false)
                            .values().get(LIST_KEY)));
            op.accept(list);
            ShopPreferences.write(conn, shopId,
                    Map.of(LIST_KEY, join(list)));
            return null;
        });
    }

    private static String require(String code) {
        String c = code == null ? "" : code.trim();
        if (c.isEmpty()) {
            throw new ErrsException.Validation("payment term is required");
        }
        if (c.length() > MAX_CODE) {
            throw new ErrsException.Validation(
                    "payment term is too long (max " + MAX_CODE + ")");
        }
        if (c.indexOf('|') >= 0) {
            throw new ErrsException.Validation(
                    "payment term must not contain '|'");
        }
        return c;
    }

    private static void at(List<String> list, int index) {
        if (index < 0 || index >= list.size()) {
            throw new ErrsException.NotFound(
                    "payment term index out of range: " + index);
        }
    }

    static String join(List<String> list) {
        return String.join("|", list);
    }

    static List<String> split(String value) {
        List<String> out = new ArrayList<>();
        if (value == null || value.isBlank()) return out;
        for (String part : value.split("\\|", -1)) {
            if (!part.isEmpty()) out.add(part);
        }
        return out;
    }
}
