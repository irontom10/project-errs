# FX-BILLING — queue item fx-edge-sweep-billing

Domain swept: `src/main/java/net/errs/engine/ar/**` (ArService — AR
payment receipt/allocation), `src/main/java/net/errs/engine/ap/**`
(ApService — AP bills/payments), `src/main/java/net/errs/internal/ap/**`
(ApModuleService, ApApiController, ApPageController). Branch
`worker/fx-edge-sweep-billing`, base main @ 40fa5a4. Suite 794 tests.

Widths verified IDENTICAL in both schemas before capping
(information_schema on errs_db_2 vs `db/portable-v1.sql`):
`payment_method` 30/30, `reference` 150/150 (effective caps are the
derived journal keys: "PAYMENT-"+112=120, "VENDOR-PAYMENT-"+105=120
into `source_reference` VARCHAR(120)), `vendor_invoice_number` 100/100,
`vendor_bill_lines.description` 500/500, `journal_lines.description`
500/500.

## CONFIRMED & FIXED

### F4 — AR payment method width cap (ArService.postPayment)

- **Defect:** `customer_payments.payment_method` is VARCHAR(30) in both
  schemas, but no AR caller caps it: AccountingApiController and
  AccountingPageController pass `method` through `Boundary.text`
  uncapped (defaulting only "CHECK" when blank), and
  WorkOrderPageController's frmPayments POST passes
  `form.getOrDefault("payment1Method", "Check")` raw. A 31-char method
  hit MySQL strict-mode 1406 "Data too long" → Invariant 500
  ("payment insert failed") where Validation 400 is owed.
- **Root cause:** the QA-3 width sweep covered AR `reference`
  (112-char derived-key cap) but never the sibling `method` field; the
  AP module caps method at 30, AR had no cap anywhere.
- **Fix:** entry cap in `ArService.postPayment` —
  `"payment method too long (max 30 characters)"` (Validation), house
  message, exactly-at-width accepted. Engine edge chosen because it is
  the single in-domain choke point covering all three callers (the two
  caller files are out-of-domain). Null method passes through
  unchanged (callers guarantee non-null; no behavior change).
- **Commit:** a96066c `fix(ar): cap payment method at VARCHAR(30) edge
  width (FX-sweep-billing)`.
- **Regression test:** `EngineBillingEdgeSweepTest` (new, shared DB via
  TestEnv): `arOverlongPaymentMethodIsValidation` (RED first:
  Invariant/1406 observed; GREEN after fix; asserts rollback — no
  payment row) + `arPaymentMethodAtWidthPosts` (QA-3 exactly-at-width
  contract, 30 chars posts). 2/2 green.

## CONFIRMED, NOT FIXED

None in-domain. Every other F4/F7/F9 candidate traced clean:

- **F7 (the named remainder — WO/invoice id references):**
  - AR allocations: `ArService.allocateOne` already validates invoice
    existence ("unknown invoice N", Validation) + shop scope +
    customer match; `postPayment` requireRef's the customer. Clean.
  - AP payments: `ApModuleService.pay` requireVendor's the vendor;
    `allocateBill` validates bill existence + shop + vendor match.
    Clean.
  - AP bills: `ApModuleService.createBill` requireVendor/requirePo/
    requirePart before the engine call. Clean.
  - Invoice lines referencing WO ids (WorkOrderService
    `insertInvoice`/`copyInvoiceLines`, engine/workorder — out of
    domain): probed, NOT a defect — the source labor/part/sublet/charge
    ids are selected from the WO's OWN child tables by work_order_id in
    the close-out transaction, never caller input; structurally
    consistent. The QA-OFFICE F7 remainder "invoices/payments line
    paths" is closed for billing: payments allocations validate,
    invoice lines need nothing.
- **F9 (date/number parse):** AP bill/payment dates go through
  `ApModuleService.date`/`dateTime` (labelled 400, ISO-normalized);
  AR dates through `Boundary.dateTime` at both controllers; engine
  signatures take typed LocalDate/LocalDateTime. `java.sql.Date.valueOf`
  only ever sees validated LocalDates. Clean.
- **F4 remainder:** AP side already capped at the module edge
  (invoice number 100, line description 500, qty/cost via
  `Money.fitWidth` 18,4/19,4, payment method 30, reference 105); AR
  reference capped 112. Only AR method was missing (fixed above).
- Duplicate-key 1062 stays Duplicate on payment reference replay
  (both services) and Validation on intra-payment duplicate invoice/bill
  (fresh payId, caller error) — contract untouched. AR allocation-sum
  strictness untouched.

## SUSPECTED (report-only)

- **Engine-level AP caps:** `ApService.payBills` caps nothing itself —
  method/reference widths are enforced only by its single caller
  `ApModuleService.pay` (30/105). Unconfirmed as a defect because the
  module is the only production caller; an engine-direct caller (e.g. a
  future test harness or lane) would resurrect the 500 class. Would
  confirm: a second caller, or an engine-level test posting an
  over-width method through `engine.ap().payBills` directly.
- **AR null method:** `postPayment(null method)` would hit the NOT NULL
  constraint as Invariant 500. Unreachable from all three enumerated
  callers (each defaults "CHECK"/"Check" on blank). Left as-is; would
  confirm: a caller that forwards a null method.

## HANDOFF (integrator / other lanes)

- **No schema changes needed** from this lane: every width probed is
  identical in errs_db_2 and portable-v1.sql; no migration, no
  portable-v1 edit, no shared-validator change.
- **AutosAccountingImport** (`net.errs.portable` — shared): payment
  reference uniqueness probed clean for F10 — AR import skips duplicate
  "ARD-<id>-P<slot>" references (SELECT-before-INSERT guard), AP import
  falls back to the canonical "AP-<hid>-<key>" reference when a legacy
  check number repeats (uq_vendor_payment_ref safe; check number stays
  recoverable via record link + notes). No change requested.
- **QA-OFFICE scoreboard:** the F7 "sweep remainder" line can now mark
  billing done (parts/labor/sublets/charges line paths remain the
  parts lane's); the billing-domain entry for this round is commit
  a96066c + EngineBillingEdgeSweepTest.

## PRE-EXISTING TEST FAILURES

Full suite under the shared lock: **794 run, 3 failures**, all
attributed away from this change (base 40fa5a4 + a96066c):

1. `EngineReportsArMktFixTest.customerListOneRowPerCustomer` — transient
   full-suite collision; GREEN alone under the lock (same attribution
   class as the FX-1 note "transient full-suite collisions (green
   alone)").
2. `VehicleWritePathTest.oversizedVehicleFieldsAreRejectedAtTheEdge` —
   red at clean HEAD per QA-OFFICE FX-1 (ambient: the Dec 17 wipe-import
   died pre-fix and shop 363 was never re-imported; owner-gated).
3. `ZipCodesGridTest.customerAddressFormWiresZipAutocomplete` — red at
   clean HEAD, same ambient cause.

`WorkOrderClosedGridTest.searchScopesTotalsAndSortsApply` (the FX-1
numericSort WIP breakage in the shared tree) is GREEN here — the WIP
sits in the main checkout, not in this worktree.

## SECOND-PASS NOTES (other defect classes, reachability-only)

- **F8 (typed-binding divergence):** AP/AR read paths bind every
  parameter through `?` args (shopId/like/limit/offset) — no raw String
  against BIGINT/DATE slots found in-domain. The shared SQL functions
  (TIMESTAMPDIFF/CURDATE) are covered by shared H2-compat
  infrastructure (out of domain). Clean.
- **F11 (display-path strictness):** no billing display path calls
  `WoCalculator.compute` — AP grids derive paid/balance via SQL
  COALESCE aggregates. Clean.
- **F10 (import-side duplicates):** see HANDOFF — probed clean.