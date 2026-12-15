# LISTS-OFFICE — lists-r3 port report

Branch `worker/lists-office`, base `0228db2`. Scope: the 15 assigned
list pages (reminders, canned, system, accounting, ap, customer
pricing). Outcome: **12 ported** (one commit per page), **1 excluded**,
**2 blocked** on ownership. No frozen file was touched
(`git diff --name-only 0228db2..HEAD` stays inside the owned packages:
`net.errs.internal.{reminders,canned,system,accounting,ap}`, their
templates under `internal/pages/{reminders,canned,system,accounting,ap}`,
`customer/pricing.html`, and tests under `net.errs.internal.*`).
Nothing pushed, nothing merged.

Every ported page follows `docs/shared-list-grid.md`: columns with
stable public keys/labels/kinds/trusted SQL expressions defined in the
module service in Java; ONE shared predicate for COUNT and rows with
filters applied before pagination; sort before LIMIT with a unique PK
tie breaker (`ListGrid.orderBy(columns, sort, pk)`); 1-based page
clamped by `ListGrid.page`; template = GET form with `data-live-list`,
`adaptiveHead` + `errs-adaptive` body, list-grid head/controls/pager
fragments, `errs-list-body` tbody; extra filters inside the same GET
form (details block or controls row); row mutation POST forms outside
the grid form. Legacy unpaginated service methods stay for the API
(`ListPageClampTest`, `EngineAccountingTest`, `AccountingApiController`,
`CannedListSearchTest` stay green).

## PORTED

| # | Page (route) | Commit | Service grid entry | Columns | Extra filters | Test |
|---|---|---|---|---|---|---|
| 1 | Due Reminders (`/reminders`) | `3ee8b3b` | `ReminderService` | reminder / customer / vehicle / lastService / due / dueMileage / status | legacy status dropdown (details block in the grid form) | `RemindersGridTest` |
| 2 | Internal reminders (`/reminders/internal`) | `52c9012` | `ReminderService` | employee / notes / date / time | — | `InternalRemindersGridTest` |
| 3 | Canned datasheet (`/canned/list`) | `ca4e125` | `CannedJobsService` | code / name / manufacturer / model / lines / active | `q` search + active dropdown (default `active` keeps the legacy view; All/Inactive new) | `CannedGridTest` |
| 4 | User management (`/system/users`) | `cbf5ae5` | `SystemService` | username / employee / active / credentials / created | — (permission/add-user blocks now cover the current page only) | `UsersGridTest` |
| 5 | AP bills (`/ap`) | `62f0aeb` | `ApModuleService` | vendor / invoiceNumber / billDate / dueDate / age / total / paid / balance / status | legacy status dropdown (open/paid/void/all) + `q` | `ApBillsGridTest` |
| 6 | AP payments (`/ap/payments`) | `2da385c` | `ApModuleService` | vendor / paidAt / method / reference / amount | legacy newest-first default preserved (`paidAt:desc` seeded via `defaultSort`) | `ApPaymentsGridTest` |
| 7 | AP sublets (`/ap/sublets`) | `f6f4d6b` | `ApModuleService` | woNumber / received / lineNumber / vendor / description / cost / sale / taxable | `q` | `ApSubletsGridTest` |
| 8 | Chart of accounts (`/accounting/chart`) | `78b05f0` | `AccountingService.chartGridPage` | code / name / type / active / balance | — | `ChartGridTest` |
| 9 | GL transactions (`/accounting/gl`) | `90c51fb` | `AccountingService.glGridPage` | number / date / desc / kind / ref / status / net | inclusive `[from, to]` range over DATE `entry_date`, validated at the edge (400, not a silent empty range); Report/Print stay as named `th:formaction` submitters to `/reports/{view,print}/gl-general-journal` | `GlGridTest` |
| 10 | AR detail (`/accounting/ar`) | `6e73a39` | `AccountingService.customerGridPage` | name / creditLimit / taxExempt | `q` general search over company/name parts only (legacy primary-key search dropped — identifier rule) | `ArGridTest` |
| 11 | Customer statements (`/accounting/statements`) | `0a81aa2` | reuses `customerGridPage` | name / creditLimit / taxExempt | — (legacy had no search box; column filters cover lookup) | `StatementsGridTest` |
| 12 | AR aging (`/accounting/aging`) | `63af6c0` | `AccountingService.agingGridPage` | customer / number / issued / total / paid / due / bucket | — | `AgingGridTest` |

Page notes:

- **Identifier rule**: no DB primary key is shown as a column, search
  field or label on any ported page; PKs stay in row links/forms and
  as the unique ORDER BY tie breaker. Legacy pages that showed PK
  columns (statements, AR, users, reminders, sublets, payments,
  bills) dropped them.
- **Aging** adds shop scope on the invoice (the legacy read was
  unscoped). Due/paid use the module `ALLOCATED_AR` allocation
  derivation (same expression as the legacy `aging()` read and the AR
  detail invoice query); the bucket `CASE` mirrors `bucket()` /
  `daysBetween()` exactly (30/60/90 boundaries; NULL issue date ages
  as zero days; future-dated invoices fall in `0-30` on both sides).
  The shared pager replaces the legacy 500-row truncation hint; the
  `ar-aging-detail` / `ar-aging-summary` toolbar links stay.
- **Chart** balance is the account's posted line sum (debit − credit)
  as a trusted SQL expression, so it sorts/filters over the whole
  list; `ChartGridTest` asserts grid rows match the legacy `chart()`
  read exactly.
- **AP** paid/balance use the module-centralized `ALLOCATED`
  derivation (same as legacy queries and `openBills`); the engine
  keeps the vendor-level balance. The 0-based legacy
  `bills()/count()/payments()/countPayments()/sublets()/countSublets()`
  stay for the API (`ListPageClampTest`); the pages converted from
  0-based to 1-based `page` in the controller.
- **Canned jobs** are global reference data (no `shop_id` column), so
  the shared predicate carries no shop scope by design; the default
  `active` filter preserves the legacy active-only view.
- **Internal reminders**: `internal_reminders.emp_id` is a free-form
  employee code in HIST, not a resolved FK — the Employee column is
  COALESCE text.
- **Users**: the unpaginated `users()` read stays for the API; the
  per-user permission/add-user forms now cover the current page only
  (51 shop users > 50-row default page).
- **GL** legacy `glEntries(from, to, accountId)` keeps its signature
  (`EngineAccountingTest`, `GlAccountFilterTest`,
  `AccountingApiController`); the page grid adds shop-scoped paging
  with the same semantics (no status filter — status is a column;
  inclusive range; entry id tie breaker; net = posted line sum,
  COALESCEd to zero as the domain's defined empty total).

## EXCLUDED

- **Customer pricing** (`/customers/{id}/pricing`,
  `templates/internal/pages/customer/pricing.html`): form-driven
  configuration page — labor/parts price-level profile form,
  negotiated hourly rate, and a custom parts-matrix textarea. Its only
  tabular part is the contracted-part-price CRUD sub-table (save /
  remove rows), whose data comes from the frozen engine
  `PricingService.contracts(id)` with no SQL-expression column
  contract and no pagination. Not a list page; nothing to port.

## BLOCKED

1. **AR Balance column** (`/accounting/ar`, `/accounting/statements`):
   the engine-owned per-customer balance (`ArService.customerBalance`,
   computed in Java per row over invoices/payments/allocations) has no
   trusted SQL expression, and `engine/ar` is not modifiable. Following
   the converted customer list precedent (which also omits balance),
   the ported pages expose no Balance column; the balance stays on the
   per-customer AR detail page (`/accounting/ar/{id}`) and on the
   statement itself. *Suggested minimal fix*: add a static
   `ArService.customerBalanceSql(...)` analogous to
   `ApService.vendorBalanceSql` and a Balance column to
   `AccountingService.customerColumns()`.
2. **Zip codes** (`/system/zip-codes`): a genuine list page (142 rows,
   `q` search, inline row edit + delete + add forms — already shaped
   for the grid contract), but `ZipCodePageController` /
   `ZipCodeService` live in `net.errs.internal.zipcode`, outside the
   modifiable package list. The template is assigned, but converting
   it alone would break the page (the controller model carries no
   columns/sort/pagination/form, and filters must not run on the
   loaded page only). *Suggested minimal fix*: extend ownership to the
   zipcode package — add `ZipCodeService.gridColumns()` +
   `gridPage(q, page, size, form)` (columns zip/city/state/stateName,
   zip as the unique tie breaker) and page/size/form params to
   `ZipCodePageController.index`.
3. **Vehicle catalog** (`/system/vehicle-catalog`): four parallel
   unpaginated reference lists (makes / models / engines /
   transmissions) under one shared `q`, served by
   `VehicleCatalogPageController` / `VehicleCatalogService` in
   `net.errs.internal.vehicle`, which is explicitly frozen. Porting
   needs both package ownership and a design decision (four grids vs.
   tabs); the framework's one-list-per-page model does not map onto it
   without that decision. Recorded rather than worked around, since
   every workaround crosses the frozen boundary.

## TEST RESULTS

- Per-commit: each port ran its grid test green before committing
  (`RemindersGridTest`, `InternalRemindersGridTest`, `CannedGridTest`,
  `UsersGridTest`, `ApBillsGridTest`, `ApPaymentsGridTest`,
  `ApSubletsGridTest`, `ChartGridTest`, `GlGridTest`, `ArGridTest`,
  `StatementsGridTest`, `AgingGridTest` — 43 tests total). All tests
  run against the dev DB (MariaDB 127.0.0.1:33080 `errs_db_2`, shop
  363, HIST data; read-only apart from nothing — no fixtures mutated
  beyond existing rows).
- Regression: `EngineAccountingTest` (7), `GlAccountFilterTest` (1),
  `ArPaymentFormTest` (2), `ArBoundaryValidationTest` (8) re-run green
  against the ported accounting module; legacy API reads unchanged.
- Full locked suite: `flock -w 7200 /tmp/errs-r2-tests.lock ./mvnw -q test`
  — 349 tests; first run had 1 failure
  (`CannedGridTest.qSearchAndActiveFilterShareThePredicate`, expected
  1 got 2). Root cause was dev-DB fixture pollution, not a port
  regression: `canned_jobs` is a shared global table and the canned
  tests insert one fixture per suite run without cleaning up — 28
  stale `CLS-` rows (from the pre-existing `CannedListSearchTest`)
  and 2 stale `CGT-` rows had accumulated, and the name-filter
  assertion matched a previous run's row. Fix (commit `6b10867`):
  fixtures get a unique name per run and are soft-deleted in a
  `finally` block in both tests; the 30 stale rows were removed from
  the dev DB. Post-fix the tests are idempotent (verified by
  consecutive green runs with no count drift), and the re-run of the
  full locked suite is green: **349 tests, 0 failures, 0 errors,
  0 skipped**.

## COMPLIANCE NOTES

- Numeric ranges inclusive; date filters include the entire ending day
  (`ListGrid.filters`: Max is `< DATE_ADD(?, INTERVAL 1 DAY)`).
- Nulls are not silently zeroed, except where the domain defines zero
  (empty journal-line sums, empty invoice allocations).
- Filter/sort submissions restart at page one (controls submit without
  `page`; the live-list driver strips `page` from live URLs).
- No new migrations, no new CDN/JS dependencies; `ListGrid.java`,
  `list-grid.html`, shared CSS/JS, the five converted reference pages,
  `accounting/trial.html`, `accounting/closing.html`, `reports/*`,
  `pom.xml`, `application*.properties`, `db/*.sql`, `TestEnv.java`
  untouched.
- Dev DB verification per page is built into the grid tests (partition
  sums against live data: reminders status, bill status 191 posted +
  69 paid, sublet taxable, chart legacy parity, aging bucket
  consistency over the whole list, customer tax-exempt partition).
