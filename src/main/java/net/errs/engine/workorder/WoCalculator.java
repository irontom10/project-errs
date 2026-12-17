package net.errs.engine.workorder;

import java.math.BigDecimal;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;

/**
 * Deterministic work-order money math (kb/08 §2.2–2.3, T1–T4).
 *
 * <p>Pure function of the line set and tax rate; no database access.
 * Rounding policy: every line amount rounds HALF-UP to cents exactly once;
 * totals are exact sums of rounded line amounts; tax rounds once on the
 * taxable base (T4: 0.08 × 102.33 = 8.1864 → 8.19).
 *
 * <p>Line semantics (verified against legacy tblWOLabor/tblWOParts and
 * ERRS work_order_labor/parts/sublets):
 * <ul>
 *   <li>labor = round2(estimated_hours × hourly_rate); taxable flag;</li>
 *   <li>part = round2(quantity × unit_price) + core_charge +
 *       hazardous_charge + federal_excise_tax; taxable flag; unit_cost is
 *       carried for COGS, never re-rounded at line level;</li>
 *   <li>sublet = sale_price; taxable flag;</li>
 *   <li>fee (shop supplies etc.) = amount; taxable flag;</li>
 *   <li>discount = amount, subtracted from gross; taxable-base treatment
 *       per {@link TaxPolicy} (legacy discount/tax interaction is an open
 *       research question O6 — policy is explicit, never silent).</li>
 * </ul>
 */
public final class WoCalculator {

    /** How discounts interact with the taxable base. */
    public enum TaxPolicy {
        /** Tax on the full gross taxable base. */
        ON_GROSS,
        /** Tax on gross taxable base minus discount (floored at zero). */
        ON_NET
    }

    /** Input line, kind-discriminated. */
    public sealed interface Line
            permits LaborLine, PartLine, SubletLine, FeeLine, DiscountLine {}

    public record LaborLine(BigDecimal hours, BigDecimal rate, boolean taxable)
            implements Line {}

    public record PartLine(BigDecimal quantity, BigDecimal unitPrice,
                           BigDecimal unitCost, BigDecimal coreCharge,
                           BigDecimal hazardousCharge, BigDecimal fet,
                           boolean taxable) implements Line {}

    public record SubletLine(BigDecimal salePrice, boolean taxable)
            implements Line {}

    public record FeeLine(BigDecimal amount, boolean taxable) implements Line {}

    public record DiscountLine(BigDecimal amount) implements Line {}

    /** Immutable computed result; all money fields cents-exact. */
    public record Totals(BigDecimal laborTotal, BigDecimal partsTotal,
                         BigDecimal partsCostTotal, BigDecimal subletTotal,
                         BigDecimal feesTotal, BigDecimal discountTotal,
                         BigDecimal grossTotal, BigDecimal taxableBase,
                         BigDecimal taxAmount, BigDecimal grandTotal) {
    }

    private WoCalculator() {}

    /**
     * @param lines    WO line set (any order, any mix)
     * @param taxRate  sales tax rate as decimal fraction (0.08); null/zero
     *                 => no tax line
     * @param policy   discount/tax interaction policy
     */
    public static Totals compute(List<? extends Line> lines,
                                 BigDecimal taxRate, TaxPolicy policy) {
        return computeInternal(lines, taxRate, policy, false);
    }

    /** Display-path totals that tolerate legacy rows the strict
     *  calculator refuses: negative quantity/price (return/credit rows,
     *  the O7 "unsupported legacy" set), negative tax rates, and null
     *  money fields (treated as zero, matching SQL woTotal's COALESCE).
     *  Everything sums as stored with the same per-line HALF-UP
     *  rounding, so list/detail views and the sort expression agree
     *  instead of one bad legacy row 400ing the whole page. Write paths
     *  (invoice posting, close-out) keep the strict {@link #compute}. */
    public static Totals computeTolerant(List<? extends Line> lines,
                                         BigDecimal taxRate, TaxPolicy policy) {
        return computeInternal(lines, taxRate, policy, true);
    }

    private static Totals computeInternal(List<? extends Line> lines,
                                          BigDecimal taxRate, TaxPolicy policy,
                                          boolean tolerant) {
        if (lines == null) throw new ErrsException.Validation("lines required");
        BigDecimal labor = Z(), parts = Z(), partsCost = Z(), sublet = Z(),
                fees = Z(), discount = Z(), taxableGross = Z();
        for (Line raw : lines) {
            // Tolerant mode: null money fields become zero (SQL
            // woTotal's COALESCE shape); negatives stay as stored.
            Line l = tolerant ? zeroFill(raw) : raw;
            switch (l) {
                case LaborLine x -> {
                    requireNonNeg(x.hours(), "labor hours", tolerant);
                    requireNonNeg(x.rate(), "labor rate", tolerant);
                    BigDecimal t = Money.product(x.hours(), x.rate());
                    labor = labor.add(t);
                    if (x.taxable()) taxableGross = taxableGross.add(t);
                }
                case PartLine x -> {
                    requireNonNeg(x.quantity(), "part quantity", tolerant);
                    requireNonNeg(x.unitPrice(), "part unit price", tolerant);
                    // Round the extended line to cents HERE, not only in
                    // the final aggregation: charge columns are
                    // DECIMAL(19,4) and the API accepts 3-4dp charges.
                    // insertInvoice copies each part line as
                    // ROUND(q*p,2)+core+haz+fet and copyInvoiceLines
                    // rounds per line, so summing raw extendeds and
                    // rounding once at the end diverges from the invoice
                    // lines whenever >=2 lines each carry sub-cent
                    // charges (two 0.005 core charges: lines total
                    // 20.02, aggregate 20.01).
                    BigDecimal sell = Money.round2(
                            Money.product(x.quantity(), x.unitPrice())
                            .add(Money.nz(x.coreCharge()))
                            .add(Money.nz(x.hazardousCharge()))
                            .add(Money.nz(x.fet())));
                    parts = parts.add(sell);
                    if (x.unitCost() != null) {
                        partsCost = partsCost.add(
                                Money.product(x.quantity(), x.unitCost()));
                    }
                    if (x.taxable()) taxableGross = taxableGross.add(sell);
                }
                case SubletLine x -> {
                    requireNonNeg(x.salePrice(), "sublet price", tolerant);
                    BigDecimal s = Money.round2(x.salePrice());
                    sublet = sublet.add(s);
                    if (x.taxable()) taxableGross = taxableGross.add(s);
                }
                case FeeLine x -> {
                    requireNonNeg(x.amount(), "fee amount", tolerant);
                    BigDecimal a = Money.round2(x.amount());
                    fees = fees.add(a);
                    if (x.taxable()) taxableGross = taxableGross.add(a);
                }
                case DiscountLine x -> {
                    requireNonNeg(x.amount(), "discount amount", tolerant);
                    discount = discount.add(Money.round2(x.amount()));
                }
                default -> throw new ErrsException.Validation("unknown line");
            }
        }
        BigDecimal gross = Money.sum(labor, parts, sublet, fees);
        BigDecimal discountR = Money.round2(discount);
        BigDecimal taxableBase;
        switch (policy) {
            case ON_GROSS -> taxableBase = Money.round2(taxableGross);
            case ON_NET -> taxableBase = Money.round2(
                    taxableGross.subtract(discountR).max(Z()));
            default -> throw new ErrsException.Validation("unknown policy");
        }
        BigDecimal rate = taxRate == null ? Z() : taxRate;
        if (rate.signum() < 0) {
            if (!tolerant) {
                throw new ErrsException.Validation("negative tax rate");
            }
            // Tolerant display path: a legacy negative tax rate sums
            // as stored instead of refusing the whole page.
        }
        BigDecimal tax = rate.signum() == 0 ? Z()
                : Money.product(taxableBase, rate);
        BigDecimal grand = Money.round2(gross.subtract(discountR).add(tax));
        return new Totals(Money.round2(labor), Money.round2(parts),
                Money.round2(partsCost), Money.round2(sublet),
                Money.round2(fees), discountR, Money.round2(gross),
                taxableBase, tax, grand);
    }

    private static void requireNonNeg(BigDecimal v, String what, boolean tolerant) {
        if (tolerant) {
            // Display path: negatives pass through as stored (zeroFill
            // nulled them out); the write paths keep the strict guard.
            return;
        }
        if (v == null || v.signum() < 0) {
            throw new ErrsException.Validation(what + " must be >= 0");
        }
    }

    /** Tolerant-mode line copy: null money fields become zero, matching
     *  SQL woTotal's COALESCE(...,0) shape. Negatives stay as stored. */
    private static Line zeroFill(Line l) {
        return switch (l) {
            case LaborLine x -> new LaborLine(nz(x.hours()), nz(x.rate()),
                    x.taxable());
            case PartLine x -> new PartLine(nz(x.quantity()), nz(x.unitPrice()),
                    x.unitCost(), nz(x.coreCharge()), nz(x.hazardousCharge()),
                    nz(x.fet()), x.taxable());
            case SubletLine x -> new SubletLine(nz(x.salePrice()), x.taxable());
            case FeeLine x -> new FeeLine(nz(x.amount()), x.taxable());
            case DiscountLine x -> new DiscountLine(nz(x.amount()));
        };
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? Z() : v; }

    private static BigDecimal Z() { return BigDecimal.ZERO; }
}
