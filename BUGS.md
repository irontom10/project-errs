# BUGS.md — engine/common bug-hunt (branch `worker/bugfix-engine`)

Scope: `src/main/java/net/errs/engine/**`, `.../common/**`, and their tests
(`src/test/java/net/errs/engine/**`, `.../replay/**`, `.../portable/**`).
Baseline: HEAD `463254d`, full suite 229 tests / 6 failures (5 + 1 error).
Final: full suite 237 tests / 2 failures (both pre-existing, data-caused —
see PRE-EXISTING TEST FAILURES). All fixes verified against the disposable
MariaDB (`errs_db_2`); every fix carries a regression test.

## CONFIRMED & FIXED

1. **`EngineHolder` published half-initialized engines and NPE'd on shops
   without a stock location** — `common/engine/EngineHolder.java`
   (`5cf93b1`).
   - `config()` unboxed a null `stock_locations` lookup (the
     `locationId == 0` guard was dead code — null unboxes before the
     check), so a shop missing its location row failed with a bare NPE
     (500) instead of the configured typed `IllegalStateException`.
   - `engine()` assigned the `engine` field before `accounts()` succeeded,
     so a failed first use cached and handed back a half-initialized
     engine (null account map) on every later call. The field is now
     assigned only after a fully validated candidate builds; retries
     re-run the load and fail with the same typed error.
   - Regression: `EngineHolderTest` (typed failure; no half-init publish).

2. **Invoice labor copy re-rounded hours before multiplying** —
   `engine/workorder/WorkOrderService.java` (`94456d9`).
   `copyInvoiceLines` computed labor line subtotals as
   `CAST(l.estimated_hours AS DECIMAL(19,4)) * l.hourly_rate`, but
   `estimated_hours` is DECIMAL(12,8) and `WoCalculator` multiplies the
   full-precision hours and rounds the product once (HALF_UP). Any hours
   value with >4 decimals produced an invoice line (and invoice total)
   that diverged from the posted WO totals — money correctness.
   - Regression: `EngineWorkOrderTest.invoiceCopyKeepsFullPrecisionLaborProduct`.

3. **`addCharge` accepted null kind/amount, failing late with 500s** —
   `engine/workorder/WorkOrderService.java` (`c449706`).
   `kind.equals("fee")` NPE'd on a null kind (500); a null amount reached
   the NOT NULL `amount` column as a raw SQLException (500). Both are now
   entry-point `ErrsException.Validation` (400), matching the method's
   contract.
   - Regression: `EngineWorkOrderTest.addChargeRejectsBadKindAndNullAmountAtEntry`.

4. **`updateWoEdit` leaked raw parse exceptions on bad form input** —
   `engine/workorder/WorkOrderService.java` (`0c8d316`).
   Malformed `salesTaxRate` (NumberFormatException), odometers
   (NumberFormatException) and dates (IllegalArgumentException from
   `java.sql.Date.valueOf`) escaped as 500s. All are parsed before the
   transaction opens and mapped to `ErrsException.Validation` (400) with
   field labels; over-precision tax rates (>6 decimals, column is
   DECIMAL(9,6)) are rejected instead of silently rounded by the driver.
   - Regression: `EngineWorkOrderTest.updateWoEditRejectsMalformedFormAsValidation`.

5. **Daily closing counted void invoices as completed WOs** —
   `engine/closing/DailyClosingService.java` (`0474c7f`).
   `summarize()`'s `woCompletedTotal` query lacked the `status <> 'void'`
   filter the `invoicesIssued` query has, so a reopened WO (invoice
   voided, GL reversed) still funded the day's completed-WO count and
   total.
   - Regression: `EngineEstimateClosingTest.reopenedWoVoidInvoiceExcludedFromDaySummary`.

6. **NULL payment reference bypassed idempotency** —
   `engine/ar/ArService.java`, `engine/ap/ApService.java` (`eb32af4`).
   `reference` is the idempotency key, checked via
   `WHERE shop_id = ? AND reference = ?` and a `(shop_id, reference)`
   unique key — SQL NULL semantics defeat both. `AccountingApiController`
   passes `null` when the field is absent, so a NULL-reference payment
   skipped the duplicate pre-check and every NULL-reference payment
   collided on the same `PAYMENT-<null>` journal source, surfacing as a
   misleading Duplicate on the *second* attempt. Both engine payment
   entries now reject a null reference with Validation at entry
   (mirrors `ApModuleService`'s existing guard; no existing caller
   passed null).
   - Regression: `EngineArApTest.nullPaymentReferenceRejectedAtEntry`,
     `EngineApTest.nullPaymentReferenceRejectedAtEngine`.

### Stale tests fixed (genuine test bugs, in-domain)

7. **`EngineCustomerTest` hardcoded shop 1** (`b09bce9`): the standalone
   engine holder used `SHOP = 1L` while the module services use the
   configured `errs.shop-id` (363 in dev/app; shop 1 only exists in
   portable mode). `ShopContext`'s contract is "the id is configuration,
   never hardcoded" — the test now derives the shop from the app's
   `ShopContext`.

8. **`EngineVendorsTest.navRegistersVendorsMenu` predates the kb/07 menu
   alignment** (`458c229`): AP surfaces (`/ap`, `/ap/payments`) were
   intentionally moved to the "Accounting Detail" menu (commit `106c45e`);
   the test still asserted them under "Vendors". Expectations updated to
   the intended structure.

9. **`EngineReportsArMktFixTest` fixtures ignored the 006 migration**
   (`06f5a24`): cust-type/cust-source reports were re-pointed from the
   `customer_kind` placeholder to the real `customer_type` /
   `customer_source` columns (commit `e9fe847`) but the fixtures only set
   `customer_kind`, so the grouped queries returned 0 rows. Fixtures now
   populate the migrated columns; stale comments corrected.

## CONFIRMED, NOT FIXED

None — every confirmed in-domain bug was fixed. The one confirmed
out-of-domain defect (unbalanced imported ledger data) is under HANDOFF
and PRE-EXISTING below.

## SUSPECTED (investigated, dismissed)

- **`WorkOrderService.reopen()` voids only the first issued invoice**
  (`querySingle`, no ORDER BY). Dismissed: `completeInternal` refuses to
  complete/reclose unless status is open/in_progress/waiting, and reopen
  sets status back to open, so at most one issued invoice can exist per
  WO at any time; reopen voids it atomically in the same transaction.
  (Verified no WO in `errs_db_2` has >1 issued invoice.)
- **`JournalPoster.reverse()` loads the original entry by id without
  `shop_id` scoping.** Dismissed: its only caller (`reopen`) supplies
  entry ids from a shop-scoped `journal_entries` query; no reachable
  cross-shop path.
- **`ApService.vendorBalanceSql` builds SQL by string concatenation.**
  Dismissed: both callers pass trusted Java constants (`"?"` placeholder
  or the `"v.vendor_id"` column reference); the contract is documented
  ("never HTTP").
- **`ApService.postBill()` `"apExpense"` magic string**: cosmetic only,
  no behavioral effect; left alone (minimize diff).

## HANDOFF

- **Imported ledger imbalance (data repair, out of domain):** HIST shop
  363 carries 167 unbalanced posted journal entries (source kinds: GL
  Transaction 117, AR Total Amount 48, AP Total Amount 2), documented in
  DEPLOYMENT.md §8 as "surfaced at import, not repaired". Debits exceed
  credits by 31,156.12 (verified against `errs_db_2`). Engine-posted entries are balanced by
  construction (`JournalPoster.validateLines` + closing Dr=Cr checks);
  this is import data. Repairing it means touching imported rows / db
  scripts (forbidden domain). It is the root cause of the two remaining
  test failures below.
- **`AccountingApiController` boundary validation:** with the engine
  guard, a missing `reference` in `POST /api/v1/accounting/ar/{id}/payments`
  now returns a clean 400; the controller could additionally validate at
  the API boundary (internal package — not touched).
- **AR detail payment form blank check numbers:** `ar_detail.html` (internal
  template) submits `reference=""` when Check Number is left blank; a
  second blank-reference payment on the same shop is then (correctly per
  contract) rejected as Duplicate. If cash payments without check numbers
  must be supported, the UI needs to generate/require a receipt number —
  template change is out of domain.

## PRE-EXISTING TEST FAILURES (baseline `463254d`, still failing, data-caused)

- `EngineAccountingTest.trialBalanceBalances` — asserts report debits ==
  credits for the session shop; the shared HIST population contains the
  167 unbalanced imported entries above. Detection net behaving as
  designed against dirty data; not a code defect.
- `EngineReportsHistValidationTest.glTrialBalanceBalancesAgainstHistoricalLedger`
  — pure-SQL assertion that posted JE debits == credits for the shop;
  same imported-data root cause. The report-vs-SQL fidelity assertions in
  the same test pass (verified separately).

The other four baseline failures were stale-test bugs and are fixed
(items 7–9 above). Final full-suite run: **237 tests, 2 failures** (only
the two above), under `flock -w 7200 /tmp/errs-test.lock ./mvnw test`.