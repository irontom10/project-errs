# LISTS-OPS — lists-r3 campaign report

Campaign: port every list page of the lists-r3 domain onto the shared
server-rendered ListGrid contract (`docs/shared-list-grid.md`), one page
per commit. Reference pattern: `parts/list.html` + `PartService`.
Local commits only — no push, no merge.

## PORTED (15 pages, 15 commits)

| # | Page | Route(s) | Commit | Columns | Smoke test |
|---|------|----------|--------|---------|------------|
| 1 | parts categories | /parts/categories | 2e24d69 | 3 | CategoryGridTest |
| 2 | labor track types | /labor/tracks | ae9b309 | 2 | LaborTrackGridTest |
| 3 | employees list | /employees | 903eb72 | 5 | EmployeesGridTest |
| 4 | low inventory | /inventory/low | bd44071 | 6 | InventoryLowGridTest |
| 5 | labor employee rates | /labor/employees | 93d30bc | 7 | LaborEmployeeGridTest |
| 6 | parts groups | /parts/groups | 34bca2e | 8 | PartGroupsGridTest |
| 7 | parts usage | /parts/usage | 41dab9a | 5 | PartUsageGridTest |
| 8 | inventory history | /inventory/history | b62e330 | 10 | InventoryHistoryGridTest |
| 9 | labor prices | /labor/prices | 6a5d87e | 4 | LaborPricesGridTest |
| 10 | vehicle lists | /vehicles, /customers/{cid}/vehicles | ebe0373 | 6 | VehicleGridTest |
| 11 | inventory on-order | /inventory/on-order | d08546f | 8 | InventoryOnOrderGridTest |
| 12 | purchase orders | /purchasing | 6e05dac | 6 | PurchasingGridTest |
| 13 | appointments | /appointments | 97217cf | 7 | EmployeesAppointmentsGridTest |
| 14 | labor type search | /labor | 1e1a60d | 7 | LaborCodesGridTest |
| 15 | closed work orders | /workorders/closed | d28ee11 | 9 | WorkOrderClosedGridTest |

Campaign-wide invariants (all 15 ports):

- COUNT and row queries share ONE predicate; sorting applies before
  LIMIT; every query carries a unique SQL tie breaker and shop scope
  (especially the financial/ledger reads: history, prices, on-order,
  purchasing, closed WOs).
- Java-defined columns only: stable public keys, labels, text/number/
  date kinds, trusted SQL expressions. Database primary keys appear
  only as link targets, row keys (`th:data-id`) and tie breakers —
  never as columns, search fields or labels. Legacy "#" / "WO ID" /
  employee-id columns were dropped or remapped onto business keys
  (labor codes keeps the legacy *label* "Labor Type ID" on the
  business `code` field, which is what the legacy quick list searched).
- Template contract per page: GET form with `data-live-list`,
  `list-grid :: controls/head/pager` fragments, `errs-list-body` on the
  result tbody; extra filters in a `<details class="errs-list-advanced">`
  block inside the same GET form; row mutation forms (group delete,
  appointment cancel, add-labor, Set Rate) outside the grid form.
- Numeric ranges inclusive; date ranges include the ending day
  (`< DATE_ADD(?, INTERVAL 1 DAY)`); nulls never silently zeroed
  (appointment expected-minutes, on-order costs, PO dates).
- Ledger-style lists open newest-first via a controller default sort
  (inventory history `occurredAt:desc`, purchase orders `number:desc`,
  closed WOs `number:desc` over an `id DESC` tie, appointments
  `startsAt:desc`); all other lists open ascending. An explicit sort
  always wins.
- Legacy toolbar buttons, row-selection scripts and statusbar bindings
  survive the ports; grid-attached scripts use table-level delegation
  so they survive live-list tbody swaps.

Page-specific decisions:

- **parts usage** — the legacy cboMake → cboModel cascade stays
  server-side: a blank make lists no lines (legacy contract), models
  narrow within the chosen make.
- **inventory on-order** — derived-table predicate keeps the standing
  at/over-reorder-point scope; legacy Pat Detail / Receive All toolbar
  deltas preserved verbatim.
- **purchasing** — legacy open/received/closed bucket scope preserved
  as an advanced filter; displayed totals keep the Money per-line
  rounding of the legacy list; list opens newest-first.
- **appointments** — the two-stage customer picker and the
  new-appointment form stay above the grid; legacy frmAppEmpSch
  employee + appointment-date filters preserved as advanced filters.
- **labor type search** — legacy q semantics (exact code, code prefix,
  title contains) preserved; track scope and the Y/N taxable/active
  flags are real filterable columns.
- **vehicle lists** — one grid query serves both modes; the per-customer
  scope is the customer's current ownership links (valid or
  open-ended), not a stale FK column.
- **workorder/list (closed)** — additive-only change to
  `WorkOrderViewService`: `closedPage` / `closedList` / `listPage` /
  `tickets` untouched, so the API and open-tickets keep working
  (verified by the full suite). The Total column mirrors the engine
  money math (`WoCalculator`: per-line HALF-UP rounding, fees,
  discounts, configured tax policy) as a trusted SQL expression, so
  sorting/filtering agrees with the engine-displayed totals; verified
  equal on fixtures (100.00 / 75.00). Displayed totals remain the
  engine's `displayTotals`. The dual-mode template's dead open-mode
  markup was dropped — only `/workorders/closed` renders this page.

## EXCLUDED

- `templates/internal/pages/estimate/list.html` — orphaned by 15dd680
  (`/estimates` renders `workorder/open-tickets`); deleted as chore
  commit 9abfc29 instead of porting a page nothing routes to.
- `parts/list`, `inventory/list`, `customer/list`, `vendor/list`,
  `workorder/open-tickets` were converted before the campaign and are
  not re-ported; they stay green (full suite below).

## BLOCKED

- None.

## SHARED-CHANGES

- None. Across all 16 commits the shared surface is byte-identical to
  the campaign start: `ListGrid.java`, `list-grid.html`,
  `errs-adaptive.css`, `errs-live-list.js` required no changes. Every
  change is module-local: services (`static xxxColumns()` +
  `gridPage`/`xxxPage`), page controllers (`@RequestParam Map`,
  `pageNumber`, rows/pagination/columns/sort/form model attrs), one
  template per page, one grid test per page.
- Campaign diff: 49 files changed, 3596 insertions(+), 614 deletions(-)
  (excluding this report).

## TEST RESULTS

- Per-page smoke tests (15 classes × 2 tests): 200 + grid model shape
  (columns/sort/pagination/form) + filter, range, scope and sort
  assertions per page — all green.
- Full suite: `flock -w 7200 /tmp/errs-r2-tests.lock ./mvnw -q test`
  → **339 tests, 0 failures, 0 errors, 0 skipped** (83 test classes),
  including the five pre-converted pages, the WO API tests and the
  portable-profile `EngineOnboardingTest`, which renders
  `/workorders/closed` (empty state + legacy from/to/paid params) on
  the in-memory database.
- Dev DB: MariaDB 127.0.0.1:33080 / `errs_db_2`, HIST shop 363. No HIST
  data mutated beyond test fixtures: fixture-driven assertions use a
  `System.nanoTime()` run suffix; destructive fixtures are deleted in
  `finally` blocks. Sort assertions compare under the DB collation
  (`utf8mb4_uca1400_ai_ci`), never Java `sorted()`.

## COMMITS (chronological)

```
2e24d69 fix(parts): port part categories to shared list grid (lists-r3)
ae9b309 fix(labor): port labor track types to shared list grid (lists-r3)
903eb72 fix(employees): port employee list to shared list grid (lists-r3)
bd44071 fix(inventory): port low inventory list to shared list grid (lists-r3)
9abfc29 chore(estimate): drop orphaned quick-estimate list template (lists-r3)
93d30bc fix(labor): port employee rate overview to shared list grid (lists-r3)
34bca2e fix(parts): port parts groups to shared list grid (lists-r3)
41dab9a fix(parts): port parts usage viewer to shared list grid (lists-r3)
b62e330 fix(inventory): port inventory history ledger to shared list grid (lists-r3)
6a5d87e fix(labor): port labor prices to shared list grid (lists-r3)
ebe0373 fix(vehicle): port vehicle lists to shared list grid (lists-r3)
d08546f fix(inventory): port inventory on-order list to shared list grid (lists-r3)
6e05dac fix(purchasing): port purchase order list to shared list grid (lists-r3)
97217cf fix(employees): port appointments list to shared list grid (lists-r3)
1e1a60d fix(labor): port labor type search to shared list grid (lists-r3)
d28ee11 fix(workorder): port closed work order list to shared list grid (lists-r3)
```