# BUG-HUNT ROUND 2 — internal domain modules

Branch `worker/r2-modules`, base `2f1e532`. Scope: `net.errs.internal.**`,
`templates/internal/**`, `templates/ups/**`, internal test trees. Engine,
common, external packages, `pom.xml`, `application*.properties`, shared
static assets, `db/*.sql` and `TestEnv.java` untouched (forbidden).

Every fix below was proven red→green (stash the main-code change, watch the
new regression test fail, restore, watch it pass) before committing. Full
suite ran under `flock -w 7200 /tmp/errs-r2-tests.lock ./mvnw -q test`
before every commit batch; no red was ever committed.

## FIXED

### 1. CSRF token missing on 13 plain-`action=` POST forms — `e042b37`

Thymeleaf's `SpringActionTagProcessor` injects the `_csrf` hidden input
only for `th:action`; forms written with a literal `action="..."` submit
without a token. Under the `app` profile (CSRF enabled) every such POST
is rejected with 403. Converted 13 forms across 10 templates to
`th:action="@{...}"` (canned detail/form, employee appointments/form,
labor prices/tracks, part group form, reminders new, system
vehicle-catalog, zipcodes).

Regression: `CsrfFormTokenTest` (app profile, real form login, walks the
rendered menu/tree and asserts every POST form carries a token). Red
before, green after.

### 2. Accounting boundary validation + ar_detail blank reference — `2b8d97b`

Round-1 HANDOFF items #2 and #3, both resolved:

- New `net.errs.internal.util.Boundary` (text/requiredText/money/id/date/
  dateTime → `ErrsException.Validation` 400 with field labels), mirroring
  the guard style already documented in `ApModuleService`.
- `AccountingApiController` + `AccountingPageController`: postPayment /
  refund / closing payloads and form params validated at the edge (amount,
  reference, receivedAt/datePaid, invoiceId, allocations, date params).
- `AccountingService.trialBalance` from/to params bounded the same way.
- `ar_detail.html`: the payment form's reference input is now `required`
  with a title explaining it doubles as the cash-payment receipt number;
  controllers enforce non-blank reference on both surfaces. A second
  blank-reference cash payment can no longer collide as "Duplicate".

Regression: `ArBoundaryValidationTest` (9 tests: API 400s, required
reference, happy path, duplicate replay 409, page-form 400s, date-param
400s on page + API + trial).

### 3. Check Mileage odometer comparison leaks other shops — `da67702`

`WorkOrderPageController` compared the entered odometer against
`MAX(odometer_out)` from `work_orders` filtered only by `asset_id`.
`work_orders` carries `shop_id` (every shop-owned table does); a
customer whose asset had a higher reading at another shop got a bogus
mileage-confirmation prompt. Added `AND shop_id = ?`.

Regression: `MileagePromptShopScopingTest` plants a 50000 reading for
shop 365 and a 100 reading for the serving shop 363; asserts a 1000
entry creates the WO directly (red before: mileconfirm 200).

### 4. Customer-family report aggregates span all shops — `552baaf`

`customers` is a global table (no `shop_id`, verified against
`errs_db_2`), but three reports joined shop-owned `work_orders` /
`invoices` without a shop filter:

- `ComCustomerReport` — `woCount` counted every shop's work orders.
- `CustomerDetailReport` — `woCount` / `totalSpent` same leak.
- `CustomerTargetingReport` — `lastService` mixed shops.

Scoped the `work_orders` LEFT JOIN to the serving shop in all three
(invoices hang off work orders, so scoping the WO join scopes the
invoices); the customer list itself still spans shops by design. Count
queries rewritten as `SELECT COUNT(*) FROM (... GROUP BY ...) t`
carrying the same placeholder — `ReportService.executeReport` shares one
arg list between base and count queries.

Regression: `ReportShopScopingTest` (2 tests: one WO per shop for the
same global customer → woCount must be 1 on both com-family reports;
other shop's service must not qualify for cust-targeting, with a
serving-shop positive control). Red before: woCount 2, leaked
lastService.

### 5. Raw parse sites return 500 on malformed input — `c02fb51`

Swept every `Long.parseLong` / `Integer.parseInt` / `new BigDecimal(...)`
/ `LocalDate(.Time).parse` site under `net.errs.internal` reachable from
form params or API bodies. Unguarded ones threw
`NumberFormatException` / `DateTimeParseException` out of controllers;
`GlobalExceptionHandler` maps those to 500 — a server error for ordinary
bad input (typed text into a numeric field, hand-edited request). Routed
through `Boundary` (extended with `idOrNull` / `moneyOrNull` /
`requiredDateTime`):

- workorder page + API: create, labor, parts, sublets, charges, punch,
  payment dialog (paymentDate, payment1)
- estimate page + API: create (customerId, assetId, validUntil), lines,
  convert
- vehicle page + API: links, transfer, catalog makeId
- system: user create/update forms + API, setup bootstrap (employeeId)
- employees: appointment create/update (startsAt, minutes, ids)
- canned: job save + line inserts (partId, laborCodeId, priceOverride)
- purchasing: PO line insert (partId, quantity, unitCost), receive qty
- AP: payment amount on `ApApiController`
- reports: view / print / JSON / CSV `from`+`to` date filters

Audited and deliberately left as-is: report-engine filter helpers
(`InvSql`, `LaborFilters`, `MktSql`, `VehSql`, `WoReportSupport` — all
already guarded), local guarded helpers (`PurchasingService.parseId`,
`ApModuleService.dateTime/date/parseId`, `PartsPageController.dec/pageNumber`,
`InventoryPageController.adjust`, `PartGroupPageController.dec`,
`ReminderPageController.num/date`, `ShopPreferences` validation), and
DB-derived parses (`AccountingService` issued dates,
`WorkOrderViewService` range bounds — guarded, `ShopPreferences.taxFraction`
— stored validated config) which are internal invariants, not input
boundaries.

Regression: `BoundaryInputSweepTest` (7 tests, one per converted surface
family). Red before: all 7 returned 500.

## CONFIRMED-NOT-FIXED

- **Dead "Post refund" form on AR detail** (`ar_detail.html`): the form
  posts to `/accounting/ar/{id}/refund`, but `ArService.refund()`
  unconditionally throws `ErrsException.State` — documented deliberate
  refusal (kb/08 O7: legacy refund semantics are an unresolved research
  question). Every submit therefore 409s. The UI is dead but harmless;
  removing it or replacing it with a disabled "not implemented" marker
  is a product decision, and the engine behaviour is intentional. Left
  untouched (minimize diff).
- **`MethodArgumentTypeMismatchException` → 500**: a non-numeric
  `@PathVariable long` (e.g. `GET /workorders/abc`) bypasses
  `ErrsException` handling and lands in the generic `Exception`
  handler as 500 instead of 400. The fix belongs in
  `net.errs.common.web.GlobalExceptionHandler` — forbidden package.
  See HANDOFF.
- **Timezone skew between JVM and DB**: host runs EST, the MySQL server
  runs UTC (`SYSTEM` zone, verified: host 2026-12-14 22:19 EST vs DB
  2026-12-15 03:19), and no `connectionTimeZone`/`serverTimezone` is set
  on the JDBC URL. Code that mixes `LocalDate.now()` /
  `LocalDateTime.now()` (JVM) with DB `CURRENT_DATE` / `NOW()` disagrees
  on "today" between 19:00 and midnight EST (daily closing, report date
  defaults). Fixing means either a JDBC URL property (forbidden
  `application*.properties`) or an engine-side date-source decision.
  See HANDOFF.

## HANDOFF

1. **`GlobalExceptionHandler` TypeMismatch → 400** (forbidden
   `net.errs.common.web`): add an
   `@ExceptionHandler(MethodArgumentTypeMismatchException.class)` (and
   optionally `HttpMessageNotReadableException`) mapping to 400. Until
   then, non-numeric path variables and unparsable request bodies
   surface as 500s. All in-domain parse boundaries are now guarded
   (fix #5), so this is the remaining 500 class.
2. **Timezone skew** (forbidden config / engine): pick one wall-clock
   authority. Options: set `connectionTimeZone=LOCAL` (or align the DB
   session zone) in `application*.properties`, or have date-defaulting
   code read the DB clock. Until decided, expect one-day "today"
   disagreement in the 19:00–24:00 EST window.
3. **Imported ledger imbalance** (carried from round 1, data repair in
   forbidden `db/` domain): HIST shop 363 carries 167 unbalanced posted
   journal entries (debits exceed credits by 31,156.12, verified against
   `errs_db_2`). Root cause of the two baseline test failures below.
4. **Refund UI decision** (product): remove or mark the dead "Post
   refund" form on AR detail, or implement refund semantics once
   kb/08 O7 is resolved.

## DECISIONS

- `th:utext` in `menu.html` is safe: the SVG is server-generated
  base64-encoded PNG; no user content flows through it. No change.
- ar_detail blank reference: chose the smaller/safer of the two
  round-1 options — make the input `required` (with a title explaining
  it doubles as the receipt number) rather than auto-generating receipt
  numbers client-side. Controllers enforce non-blank on both surfaces.
- Boundary validation mirrors `ApModuleService`'s existing guard style
  (same message shapes) instead of introducing bean-validation, to keep
  the diff small and consistent.
- Shop-scoping fixes split into two commits (one-commit-per-fix rule):
  odometer query (D) and the three report families (E); the scoping
  test file was trimmed/extended accordingly so each commit carries
  exactly its own regression.
- Report count queries carry the shop placeholder as a subquery because
  `executeReport` shares one arg list between base and count queries.
- Report scoping scopes the `work_orders` join only — `customers` is
  global by design, so the customer list still spans shops; only the
  aggregates (woCount/totalSpent/lastService) are shop-scoped.
- Boundary sweep scope: form/API edges only. DB-derived and
  already-guarded parse sites were audited and left alone (internal
  invariants; unnecessary churn is failure surface).
- `CsrfFormTokenTest` runs under the `app` profile (the only profile
  with CSRF enabled) and needs an `is_owner=TRUE` user — non-owner
  accounts without permission rows are deny-all (migration 011).

## TEST RESULTS

- Baseline (`2f1e532`): 278 tests, 2 failures — the two documented
  data-caused ones (167 unbalanced imported HIST entries):
  `EngineAccountingTest.trialBalanceBalances`,
  `EngineReportsHistValidationTest.glTrialBalanceBalancesAgainstHistoricalLedger`.
- After all five fix batches: **298 tests, 2 failures — the same two
  data-caused baseline failures, no new failures.** 20 new regression
  tests (CsrfFormTokenTest 1, ArBoundaryValidationTest 9,
  MileagePromptShopScopingTest 1, ReportShopScopingTest 2,
  BoundaryInputSweepTest 7), each proven red before its fix.
- Every suite run under `flock -w 7200 /tmp/errs-r2-tests.lock
  ./mvnw -q test` (shared dev MySQL `errs_db_2` at 127.0.0.1:33080);
  no red committed at any point.
