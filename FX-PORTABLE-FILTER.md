# FX-PORTABLE-FILTER — F8 typed-binding divergence audit (remaining read-filter paths)

Lane: `worker/fx-portable-filter-audit` · Queue item: fx-portable-filter-audit ·
Date: 2026-12-17 · Domain: `src/main/java/net/errs` read filters +
`src/test/java/net/errs/portable` tests.

## Method

Enumerated every read path in `net.errs.internal.*` (+ `net.errs.engine`
read helpers) for filters that bind a raw String against a typed SQL slot
(BIGINT/DATE). Discovery patterns: `(? = '' OR`, `(? = 0 OR`,
`(? IS NULL OR`, `setObject`, `Boundary.`, `WHERE .*_id = ?`, date-range
`>= ?`/`<= ?`, every `@RequestParam String` / `Map<String,String> form`
parameter reaching a SQL comparison, and every report-family filter
helper. Column types verified against `db/portable-v1.sql` (the exact
PortableStore schema) and the migration files — a VARCHAR column compared
against a String binds text-to-text and cannot diverge (this ruled out the
Labor track filter, the Part group filter and the Parts-usage
make/model filter as non-defects).

Canonical defect (QA-6 reference, `EmployeesService.appointmentPage`,
already fixed — not re-fixed): raw String bound against a BIGINT/DATE
slot inside the `(? = '' OR col = ?)` guard. MySQL coerces garbage
silently (empty result); H2 (MODE=MySQL) throws a per-row conversion
error → Invariant 500. Valid numeric/date strings coerce fine, so the bug
fires only on GARBAGE input WITH rows present — a zero-row probe hides
it. Canonical fix: validate at the edge (`Boundary.id` / `Boundary.date`
→ labelled 400), bind the RAW string to the `(? = '' OR ...)` sentinel
slot and the TYPED value (Long / `java.sql.Date.valueOf(...)`) to the
comparison slot — one 400 contract on both profiles.

Test rule applied: every dialect-dependent (F8) proof runs on the
portable profile with a SEEDED fixture row via `--experiment` launch +
app-POST seeding (EngineOnboardingTest helper pattern); fixtures are
created in-test and the experiment DB is disposable per launch.
`H2GridSqlCompatTest` extended for the new shared-SQL bind surface.

## CONFIRMED & FIXED

### 1. `AccountingService.glEntries` — GL API date-range filter (commit 98c7a81)

- Path: `GET /api/v1/accounting/gl?from=&to=&accountId=`
  (`AccountingApiController.gl` → `AccountingService.glEntries`).
- Defect: the raw `from`/`to` query strings bound BOTH the
  `(? = '' OR j.entry_date >= ?)` sentinel slot AND the DATE comparison
  slot (`journal_entries.entry_date` is DATE). Garbage (`from=abc`):
  MySQL coerced to a zero date (empty result); H2 threw
  `IllegalArgumentException: abc` in `DateTimeUtils.parseDateValue` per
  row → `ErrsException.Invariant` → 500. The page path
  (`/accounting/gl` → `glGridPage`) was already clean (Boundary.date at
  the edge, typed LocalDate binds) — only the API path diverged.
- Fix (canonical shape): `Boundary.date` validates `from`/`to` at the
  service edge (labelled 400), `Boundary.dateRange` enforces the house
  inverted-range contract the GL page already enforces (QA-OFFICE F1:
  an impossible period is a 400, never a silently empty page), the raw
  trimmed strings bind the sentinel slots and
  `java.sql.Date.valueOf(...)` binds the comparison slots. Signature
  unchanged — all existing callers (API controller, `GlAccountFilterTest`,
  `GlAdjustmentTest`, `EngineAccountingTest`) pass untouched.
- RED evidence (before fix): `PortableGlFilterTest` failed
  `expected: <400> but was: <500>` on `?from=abc`, root cause
  `IllegalArgumentException: abc` — with the seeded fixture row visible
  (baseline assertion passes first, proving the zero-row probe does not
  hide the bug).
- GREEN evidence: `PortableGlFilterTest` 1/1, `H2GridSqlCompatTest`
  14/14 (incl. the new `glDateRangeGuardBindShapeExecutesOnH2` pin),
  `GlAccountFilterTest` 1/1, `GlAdjustmentTest` 5/5,
  `EngineAccountingTest` 8/8.
- Tests added:
  - `net.errs.portable.PortableGlFilterTest` — `--experiment` launch,
    setup, app-POST seeding of one balanced GL adjustment against the
    seeded chart of accounts (`X-CSRF-TOKEN` header, the app's own ajax
    convention), then: fixture visible through the API; garbage `from`
    and `to` → 400; valid inclusive window keeps the fixture; disjoint
    window excludes it; inverted range → 400.
  - `H2GridSqlCompatTest.glDateRangeGuardBindShapeExecutesOnH2` — pins
    the exact production bind shape of the guard against the PortableStore
    dialect: empty sentinel + empty-string comparison-slot binds keep
    every seeded row (the fold path the service uses when the filter is
    absent), and raw-sentinel + typed `java.sql.Date` comparison binds
    filter inclusively.

## CONFIRMED-NOT-FIXED

None. The only remaining F8-shaped path is dead code (below).

## SUSPECTED

None carried. Two near-misses examined and cleared (no dialect
divergence — identical behavior on both profiles):

- `WoSubletFamilyReport` `vendorId` filter: non-numeric values are
  ignored (predicate dropped) on BOTH profiles — a product choice, not
  a divergence. Same pattern in `CustomerHistoryReport` /
  `ArCustomerStatementsReport` / `ArDetailAgingReport` /
  `CustomerSourceReport` / `CustomerTypeReport` / `OrderFormReport` /
  `InventorySingleRoReport` (id-or-name fallback: numeric → typed Long
  slot, garbage → text slot). No 400, but no two-profile divergence.
- `ListGrid.filters` date columns bind the validated date STRING
  (`min.toString()`) against DATE slots. The value is
  `LocalDate.parse`-validated at the edge (garbage → 400) and a valid
  YYYY-MM-DD string converts cleanly on H2 MODE=MySQL — pinned by
  `dateMaxFilterExecutesOnH2` and `arPaymentPageSqlExecutesOnH2`.
  Clean; no change needed.

## HANDOFF

1. **`EmployeesService.listAppointments` (dead code, F8-shaped).**
   The non-paged legacy appointment list has NO caller anywhere in
   `src/main` or `src/test` (superseded by the paged `appointmentPage`,
   QA-6-fixed). Its `apDate` parameter still binds a raw String against
   `(? = '' OR DATE(a.starts_at) = ?)` — the exact F8 shape (its
   employee filter is already typed: `(? = 0 OR ...)` binds a Long).
   Per the audit method, dead code is noted, not fixed. Product
   decision: delete the method, or apply the canonical shape if it is
   ever re-wired.
2. **Write paths**: audited for F8 shape, all clean — every write-path
   date/id bind is typed with a labelled 400 (`Boundary.id/idOrNull/
   date`, `PurchasingService.date`, `ReminderPageController.num`,
   `EstimatePageController.blankId`, `EmployeesPageController` punch).
   No write-path finding to hand off; the write-path lane owners have
   nothing queued from this audit.
3. No forbidden file needed touching: no migration, no
   `db/portable-v1.sql` alias, no build file, no template. The fix is
   service-local; the compat pin lives in the portable test lane.

## PRE-EXISTING FAILURES

Full suite under the lock (`flock -w 7200 /tmp/errs-tests.lock ./mvnw test`),
twice:

- **Run 1**: 830 tests, 1 failure —
  `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind`
  ("cust type rows ==> expected: <2> but was: <0>"). Transient:
  discriminated by rerunning the class alone (8/8 green), and the
  full suite rerun below is green. Same category as the known
  `EngineJournalTest.concurrentPosters` transient collision.
  Pre-existing and unrelated to this lane: the failing family groups
  by `customers.customer_type` under a `q=<run suffix>` pin in the
  engine-report lane's own fixtures; this lane touched only
  `AccountingService.glEntries` binds and the two portable tests.
- **Run 2**: **830/830 green, BUILD SUCCESS** (1:31).

Fix-lane verification runs (all under the lock):
`PortableGlFilterTest` RED (`expected 400, was 500`, root cause
`IllegalArgumentException: abc`) → GREEN after the fix;
`H2GridSqlCompatTest` 14/14 (incl. the new bind-shape pin);
`GlAccountFilterTest` 1/1, `GlAdjustmentTest` 5/5,
`EngineAccountingTest` 8/8 (existing dev-profile callers of
`glEntries`, untouched).

## Full candidate inventory (every filter audited, verdict each)

Verdict keys: **CLEAN** (typed/validated at the edge or text-to-text —
no divergence), **FIXED** (this lane), **DEAD** (no caller — HANDOFF),
**REF** (canonical QA-6 reference, not re-fixed).

### Shared surfaces

| Surface | Filter | Verdict |
|---|---|---|
| `common/web/ListGrid.filters` | all grid column filters (text LIKE / number BigDecimal / date LocalDate validated → 400) | CLEAN (baseline — every ListGrid-driven grid inherits this) |
| `common/web/GlobalExceptionHandler` | `MethodArgumentTypeMismatch` → 400 (covers `@RequestParam Long` params) | CLEAN |
| `internal/util/Boundary` | edge validators (`id`, `idOrNull`, `date`, `dateRange`, `dateTime`, `money`) | CLEAN (house helper) |

### Accounting

| Surface | Filter | Verdict |
|---|---|---|
| `AccountingService.glEntries` (API `/api/v1/accounting/gl`) | `from`/`to` raw String → DATE slots | **FIXED** (98c7a81) |
| `AccountingService.glEntries` | `accountId` Long → `(? IS NULL OR ledger_account_id = ?)` | CLEAN (Spring-typed; mismatch → 400) |
| `AccountingService.glGridPage` (page `/accounting/gl`) | from/to typed LocalDate conditional binds | CLEAN |
| `AccountingService.trialBalance` | from/to → `Boundary.date` + `dateRange` | CLEAN |
| `AccountingApiController` `/trial`, `/closing`, `/adjustments`, `/close` | Boundary at the edge | CLEAN |
| `AccountingPageController` `/accounting/gl`, `/trial`, `/closing` | Boundary.date at the edge | CLEAN |
| `AccountingService.arList` / `arDetail` / `statement` | q text; customerId typed | CLEAN |
| `PaymentTypesService` | no filter binds | CLEAN |

### Employees / appointments

| Surface | Filter | Verdict |
|---|---|---|
| `EmployeesService.appointmentPage` | employeeId/apDate | REF (QA-6, canonical shape) |
| `EmployeesService.listAppointments` | apDate raw String → `DATE(a.starts_at)` slot | **DEAD** — HANDOFF#1 |
| `EmployeesService.gridPage` | status whitelist + q text + ListGrid | CLEAN |

### Work orders / estimates / closed

| Surface | Filter | Verdict |
|---|---|---|
| `WorkOrderViewService.SEARCH` + `listPage`/`openPage` | q text LIKE ×7 | CLEAN |
| `WorkOrderViewService.closedPage`/`closedGridPage` | from/to `LocalDate.parse` → 400, typed binds, `Boundary.dateRange` | CLEAN |
| `WorkOrderViewService.tickets` (All Open Tickets) | tab switch (static SQL) + ListGrid | CLEAN |
| `WorkOrderViewService.customerSearchSql` (customer picker) | 8 text LIKE/EXISTS filters | CLEAN |
| `WorkOrderViewService.partSearchWhere/Rank` (WO part picker) | text number/description/alias | CLEAN |
| `WorkOrderPageController.laborReminders` | dueFrom/dueTo `parseDueDate` → 400, typed Date binds (`ReminderService.byCustomerAndAsset`) | CLEAN |
| `ClosedWorkOrderService.list` | q text | CLEAN |
| `EstimateViewService.list`/`tickets` | q/number text | CLEAN |
| `EstimatePageController` form/create | `Boundary.id`/`blankId` typed | CLEAN |

### Labor

| Surface | Filter | Verdict |
|---|---|---|
| `LaborService.codes`/`codePage` | track String → `labor_codes.track_id` — **VARCHAR(50)** (migration 010 + portable-v1) | CLEAN (text-to-text; not a typed slot) |
| `LaborService.pricePage`/`priceRows`/`codeSearch` | code/title text LIKE | CLEAN |
| `LaborService.commissionSummary` (page `/labor/commissions`) | employee `@RequestParam Long` + from/to `parseDate` → 400 typed | CLEAN |

### Parts / inventory / usage

| Surface | Filter | Verdict |
|---|---|---|
| `PartService.listWhere`/`listRank` + search filters | q/partNumber/alternateNumber/sku/description/tireSize text; `tires` flag; `groupId` String → `parts.group_id` **VARCHAR(50)** | CLEAN |
| `PartService.abcdRows` (page `/parts/price-update`) | vendor `@RequestParam Long` typed; group VARCHAR text | CLEAN |
| `PartGroupService.list`/`gridPage` | group_id/description text | CLEAN |
| `PartUsageService.gridPage` | make/model String → **VARCHAR(50)** columns | CLEAN |
| `InventoryService` low/on-order lists | q text + ListGrid | CLEAN |
| `InventoryService.backorderPage` | vendor `Long.parseLong` → labelled 400; letter range text-to-text | CLEAN |
| `InventoryService.worthPage` | q + letter range text | CLEAN |

### Reminders / inspections / standard recommendations

| Surface | Filter | Verdict |
|---|---|---|
| `ReminderService.reminders`/`gridPage` | status String → VARCHAR status (whitelist `""/active/done` → 400 in gridPage) | CLEAN |
| `ReminderService.byCustomerAndAsset` | customerId/assetId typed Long; dueFrom/dueTo typed `java.sql.Date` | CLEAN |
| `ReminderPageController` create/num/date helpers | typed with 400 | CLEAN |
| `InspectionService` templateList/inspectionList/assetInspectionList/inspectionResults | code/name text LIKE; WO/asset ids typed Long | CLEAN (pinned in H2GridSqlCompatTest) |
| `StandardRecommendationsService.list` | title/detail text LIKE | CLEAN |

### Customers / vendors / AP / purchasing

| Surface | Filter | Verdict |
|---|---|---|
| `CustomerService.list`/`gridPage` + `phoneSearchPredicate` | name/phone text LIKE | CLEAN |
| `VendorService.list`/`gridPage`/`bills`/`payments`/`catalog` | code/name/phone text; vendorId typed long | CLEAN |
| `ApModuleService.bills`/`billsGridPage`/`payments`/`paymentsGridPage`/`sublets` | status whitelist → static SQL literals; q text | CLEAN |
| `PurchasingService` lists/grids | statusFilter whitelist → static SQL; q text; ListGrid | CLEAN |
| `PurchasingService.updateNotes` (write path) | `date()` → 400, `ps.setDate` typed | CLEAN |

### Banking

| Surface | Filter | Verdict |
|---|---|---|
| `BankingService.bankAccounts` (frmBankSearchDialog) | searchType whitelist → 400; accountType/accountNumber/bankName text | CLEAN |
| `BankingService.register` (frmCheckSearchDialog) | checkNumber `parseLong` → 400 typed; depositDate `Boundary.date` typed; payee/memo/adjustmentType text/whitelist | CLEAN |
| `BankingService.drawerRange` | typed LocalDate | CLEAN |
| `BankingService` static SQL (unlinked receipts, drawer tender) | typed binds | CLEAN (pinned in H2GridSqlCompatTest) |

### Vehicles / system / attachments / misc

| Surface | Filter | Verdict |
|---|---|---|
| `VehicleService` lists/grids | vin/unit/manufacturer/model/serial text; customerId/assetId typed | CLEAN |
| `VehicleCatalogService` grids | name text | CLEAN |
| `ZipCodeService` list/lookup | zip/city/state text | CLEAN |
| `AttachmentController`/`AttachmentService` | entityType text; entityId typed Long | CLEAN |
| `GroupsService` / `SystemService.users` grids | name text + ListGrid | CLEAN |
| `CannedJobsService.list`/`gridPage` | code/name text | CLEAN |
| `engine/closing/DailyClosingService` `DATE(x) = ?` | typed LocalDate from controllers | CLEAN |

### Reports surface (107 families)

| Surface | Filter | Verdict |
|---|---|---|
| `ReportService.ReportParams` (from/to) | typed LocalDate + inverted-range 400 (QA-4) | CLEAN |
| `ReportApiController` / `ReportPageController` (JSON/CSV/PDF/view/print) | `Boundary.date(from/to)` at every entry | CLEAN |
| AP family `idFilter` (ApPayments/ApPurchaseOrder/ApPurchasesDr/Deposit/GlBalanceSheet/GlGeneralLedger/GlIncomeStatement/GlTransactionDetails/GlTransactionSummary/Appointment/CashDraw/CheckPrint/CheckRegister) | `Long.parseLong` → labelled 400 | CLEAN |
| `BankingReportFilters.id` / `LaborFilters.num` | labelled 400 | CLEAN |
| `GlGeneralJournalReport` account filter | labelled 400 | CLEAN |
| `WoReportSupport.filterEqId`/`dateTimeRange` | typed Long (garbage ignored — both profiles) / typed `java.sql.Date` | CLEAN |
| id-or-name fallbacks (CustomerHistory/ArCustomerStatements/ArDetailAging/CustomerSource/CustomerType/OrderForm/InventorySingleRo) | numeric → typed Long slot; garbage → text slot | CLEAN (no divergence; see SUSPECTED) |
| `VendorListReport` active filter | `Integer.parseInt` → labelled 400 | CLEAN |
| `CustomerReportSelectorService.appendSeen` | typed `java.sql.Date` window binds | CLEAN (pinned in H2GridSqlCompatTest) |

## Test infrastructure notes

- New: `src/test/java/net/errs/portable/PortableGlFilterTest.java`
  (F8 red-green proof, `--experiment` + app-POST seeding).
- Extended: `H2GridSqlCompatTest` (+1 test:
  `glDateRangeGuardBindShapeExecutesOnH2`) — the guard's two production
  bind shapes pinned against the exact PortableStore dialect.
- No shared infrastructure, migration, alias or build change needed.
