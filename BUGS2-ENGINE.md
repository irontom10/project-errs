# BUGS2-ENGINE.md — engine/common bug-hunt round 2 (branch `worker/r2-engine`)

Scope: `src/main/java/net/errs/engine/**`, `.../common/**`, `.../external/**`
and their tests (`src/test/java/net/errs/{engine,replay,portable}/**`,
top-level `src/test/java/net/errs/*.java`). Baseline: HEAD `2f1e532`,
full suite 278 tests / 2 failures (both the documented pre-existing pair —
see TEST RESULTS). Consolidation verdict (part 1): the EngineHolder
consolidation regressed nothing — the baseline failures are exactly the
two known data-caused ones from round 1. Final: full suite 287 tests /
2 failures (same pair). All fixes verified against the disposable MariaDB
(`errs_db_2`, 127.0.0.1:33080); every fix carries a regression test that
was verified to fail pre-fix for the documented reason. Commits are
local-only (no push/merge), one per verified fix, conventional messages
suffixed `(bug-hunt-r2)`.

## FIXED

1. **`reopen()` reversed unrelated WOs' close entries (LIKE wildcards) and
   could never run after a reclose** — `engine/workorder/WorkOrderService.java`
   (`33e0a43`, two bugs, one query rewrite).
   - *Wildcard corruption:* the close-entry selector built
     `source_reference LIKE '<woNumber>:close%'` from free-form user input.
     A WO number containing `%` or `_` matched other WOs' references:
     reopening `WD_` reversed `WDX`'s `:close2` entry — another WO's GL
     voided while its invoice stayed issued. The pattern is now escaped
     (`!`/`%`/`_`) and matched with `ESCAPE '!'` (ListGrid precedent); the
     close-1 branch stays an exact `= ?` bind. Dev data currently has 0
     wildcard WO numbers, but numbers arrive unvalidated from HTTP.
   - *Reopen-after-reclose:* reversed originals keep `status = 'posted'`
     (immutability), so a second reopen re-selected close-1, `reverse()`
     raised Duplicate, and the whole reopen rolled back — a WO could never
     be reopened after a reclose. The selector now skips entries that
     already have a reversal (`NOT EXISTS` on `reverses_journal_entry_id`).
   - Regressions: `EngineWorkOrderTest.reopenWildcardWoNumberDoesNotTouchOtherWosEntries`
     (pre-fix: `expected: <0> but was: <1>` — WDX's entry reversed),
     `EngineWorkOrderTest.reopenAfterRecloseSucceedsAndReversesOnlyOutstandingEntries`
     (pre-fix: `Duplicate: entry ... already reversed`).

2. **`WoCalculator` part-line extendeds diverged from invoice lines on
   sub-cent charges** — `engine/workorder/WoCalculator.java` (`c32409d`).
   Charge columns are DECIMAL(19,4) and the engine API `addPart` accepts
   3–4dp charges, but `insertInvoice` copies each part line as
   `ROUND(q*p,2)+core+haz+fet` and `copyInvoiceLines` rounds per line,
   while the calculator summed raw extendeds and rounded once at the end:
   two 0.005 core charges produced header 20.01 against invoice line sum
   20.02. Each extended line is now rounded to cents (HALF_UP, matching
   SQL ROUND) before accumulation; the taxable base inherits the same
   rounded values. No effect on existing data: 175 `work_order_parts` rows
   carry nonzero charges, none with >2 decimals (verified against
   `errs_db_2`), and HTTP callers currently pass null charges.
   - Regression: `EngineWorkOrderTest.subCentPartChargesRoundPerLineMatchingInvoiceLines`
     (pre-fix: partsTotal 20.01 vs line sum 20.02).

3. **Same invoice/bill allocated twice in one payment surfaced as Invariant
   500** — `engine/ar/ArService.java`, `engine/ap/ApService.java` (`7bd63f7`).
   The allocation PKs `(customer_payment_id, invoice_id)` and
   `(vendor_payment_id, vendor_bill_id)` make a duplicate invoice/bill in
   one payment's allocation list a 1062. The payment id is fresh, so the
   collision can only be an intra-list duplicate — a caller error. Both
   `allocateOne` and `allocateBill` now map 1062 to Validation ("already
   allocated in this payment"), following the payment-insert pattern. The
   ceiling-overflow Invariant is deliberate tested design
   (`EnginePaymentIsolationTest`) and was left alone.
   - Regressions: `EngineArApTest.sameInvoiceTwiceInOnePaymentIsValidation`,
     `EngineArApTest.sameBillTwiceInOnePaymentIsValidation`
     (both pre-fix: `Invariant: database failure: Duplicate entry ... PRIMARY`).

4. **`postBill` accepted negative unit costs and zero totals, failing late
   with Invariant 500** — `engine/ap/ApService.java` (`8b4745b`).
   Qty > 0 was checked at entry, unitCost was not: a negative unit cost
   flowed into a negative subtotal (or a zero total from zero costs) and
   reached `JournalPoster.validateLines` as Invariant ("negative line
   amount" / "zero-amount line"). Credit memos are unsupported (like
   refunds) and zero-line journals are a rejected legacy defect class
   (kb/08 §5.3), so negative unit costs and non-positive totals are now
   Validation at entry, before any insert.
   - Regressions: `EngineArApTest.negativeBillLineCostRejectedAtEntry`,
     `EngineArApTest.zeroTotalBillRejectedAtEntry` (both pre-fix: the
     respective Invariant from validateLines).

5. **`createWo`/`createEstimate` duplicate races surfaced as Invariant 500**
   — `engine/workorder/WorkOrderService.java`,
   `engine/estimate/EstimateService.java` (`4cf933c`).
   Both pre-check for a duplicate number and then insert; under
   REPEATABLE READ the pre-check can miss a concurrent same-number commit,
   and the INSERT collides on `uq_work_order_number` /
   `uq_estimate_number`. The 1062 now maps to Duplicate (the idempotent
   outcome), matching the ArService/ApService payment-insert pattern.
   - Regressions reproduce the race deterministically (snapshot the tx,
     commit the competing row behind it from a second connection, then
     create inside the same tx — the pre-check's consistent read cannot
     see it, the unique index's current read does):
     `EngineWorkOrderTest.racedDuplicateWoNumberIsDuplicateNotInvariant`,
     `EngineEstimateClosingTest.racedDuplicateEstimateNumberIsDuplicateNotInvariant`
     (both pre-fix: `Invariant: database failure: Duplicate entry ...`).

## CONFIRMED, NOT FIXED

1. **`ApService.receivePoLine` looks up `purchase_order_lines` without
   shop scope.** Dismissed as unreachable, matching the round-1 precedent
   for `JournalPoster.reverse()`'s by-id lookup (BUGS.md SUSPECTED):
   `purchase_order_lines` has no `shop_id` column, and its only caller
   (internal `PurchasingService`) derives every line id from a shop-scoped
   PO — `requirePoStatus` filters `AND shop_id = ?` (NotFound for a foreign
   PO), `requireLine` then confirms PO membership for single receipts, and
   receive-all iterates `lines(conn, poId)` of the same shop-scoped PO.
   Below that boundary, `parts` are global (no `shop_id`, unique
   `part_number` across shops) and `InventoryService.record` keys stock by
   `part_id` alone, so a PO-line shop filter would be the only boundary in
   a globally-keyed inventory path. No reachable cross-shop path; no test.

## HANDOFF

- **Imported ledger imbalance (data repair, out of domain — unchanged from
  round 1):** HIST shop 363 carries 167 unbalanced posted journal entries
  (GL Transaction 117, AR Total Amount 48, AP Total Amount 2; DEPLOYMENT.md
  §8 "surfaced at import, not repaired"). Root cause of the two remaining
  test failures; repairing means touching imported rows / db scripts
  (forbidden domain). See BUGS.md HANDOFF.
- **Ceiling-overflow allocations remain Invariant by design:**
  `EnginePaymentIsolationTest.partialPaymentsRespectRemainingBalanceAndShop`
  and `competingPaymentsCannotExceedBalance` assert Invariant for
  over-balance payments (including the losing concurrent payment). If the
  integrator wants contention outcomes to map to 400/409 instead of 500,
  that is a deliberate semantic change, not a bug fix.
- **`reopen()` voids at most one issued invoice** (`querySingle`, no ORDER
  BY): still sound — round-1 dismissal holds (completeInternal refuses to
  complete/reclose unless open-family status, and reopen resets status, so
  at most one issued invoice can exist per WO).

## TEST RESULTS

- Suite command: `flock -w 7200 /tmp/errs-r2-tests.lock ./mvnw -q test`
  (lock held for every pre-commit batch; never committed red).
- Baseline `2f1e532`: **278 tests, 2 failures** — exactly the documented
  pre-existing pair (consolidation regressed nothing).
- Final: **287 tests, 2 failures** — the same pair, unchanged:
  - `EngineAccountingTest.trialBalanceBalances:150` —
    `expected: <0> but was: <1>`
  - `EngineReportsHistValidationTest.glTrialBalanceBalancesAgainstHistoricalLedger:96` —
    `expected: <0> but was: <1>`
  Both caused by the 167 unbalanced imported entries (HANDOFF); they are
  detection working as designed against dirty data, not code defects.
- 9 new regression tests (items 1–5 above); each verified to fail pre-fix
  for its documented reason (stash the main change, rerun) and pass
  post-fix. `EngineWorkOrderTest` 21/21, `EngineArApTest` 14/14,
  `EngineEstimateClosingTest` 6/6 and `EnginePaymentIsolationTest` 4/4
  green.

Commits (local only, on `worker/r2-engine`, atop `2f1e532`):

- `33e0a43` fix(workorder): escape LIKE wildcards and skip reversed entries in reopen() (bug-hunt-r2)
- `c32409d` fix(workorder): round part-line extendeds per line in WoCalculator (bug-hunt-r2)
- `7bd63f7` fix(ar,ap): duplicate invoice/bill in one payment is Validation, not Invariant (bug-hunt-r2)
- `8b4745b` fix(ap): validate bill line unit cost and total at entry (bug-hunt-r2)
- `4cf933c` fix(workorder,estimate): map unique-key 1062 on create to Duplicate (bug-hunt-r2)
- this report: `BUGS2-ENGINE.md`
