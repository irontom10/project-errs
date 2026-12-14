# BUGS.md — module bug-hunt report

Branch `worker/bugfix-modules`, base `463254d` (main), 27 commits, tree clean at
`3a447f6`. Local only — nothing pushed/merged/rebased.

Domain: `net.errs.internal/**` Java, `templates/internal/pages/**`,
`templates/ups/**`, module CSS referenced from owned pages,
`src/test/java/net/errs/internal/**`. Forbidden (read-only) domains respected:
engine, common, external, ups Java, shared layout/fragments/errors templates,
pom, properties, shared config, `a2k.css`, `db/*.sql`, `TestEnv.java`.

Method: full service + template audit (parallel subagent scans, every finding
re-verified against code, schema and engine contracts); fixes on the local
disposable MariaDB (`errs_db_2`, persistent — fixtures unique/idempotent) and
H2 experiment mode; full suite only under `flock /tmp/errs-test.lock`.

Final suite state: **270 tests, 5 failures + 1 error — exactly the six
pre-existing engine failures** listed at the bottom (all reproduce on base
`463254d`). Every campaign-induced regression was fixed during the hunt.

## CONFIRMED & FIXED

Each fix is its own commit (`fix(<area>): … (bug-hunt)`). Tests run against the
persistent dev DB unless noted.

### Accounting / AR / AP

| # | Bug / root cause | Fix | Commit | Regression test |
|---|---|---|---|---|
| 1 | AR payment POST NPE'd when the `allocAmount` list was absent (form posts no allocations for unallocated payments) | null guard → empty list | `3f79529` | `ArPaymentFormTest` (fixture made idempotent in `237b403`: unique receipt reference) |
| 2 | GL list accepted an `accountId` param and ignored it — both callers passed `null`, no route exposed it; javadoc lied | wired the filter (`EXISTS` on a journal line for the account); API exposes `?accountId=` | `8df80c9` | `GlAccountFilterTest` |
| 3 | Dangling vendor id in a bill/payment payload raised `NotFound` (404) after the vendor sweep — but a payload reference is *input*, not a resource; engine contract (`EngineApTest`) expects `Validation` | `ApModuleService.requireVendor` (Validation, same pattern as `requirePo`/`requirePart`); sub-view GETs (`openBills`, `vendors.bills/payments/balance`) keep NotFound/404 | `3a447f6` | `NotFoundKindsTest.apPayloadVendorRefsAreInputNotResources`; `EngineApTest.invalidApInputsRejected` green |

### Customer / vendor

| # | Bug / root cause | Fix | Commit | Regression test |
|---|---|---|---|---|
| 4 | Contact/address deletes were unscoped (`DELETE … WHERE contact_id = ?`): another customer's row with the same id would be deleted | parent-scoped `DELETE … AND customer_id = ?`, 0 rows → NotFound | `7b0c767` | `CustomerChildDeleteTest` |
| 5 | Vendor `active` flag parsed with `Boolean.parseBoolean` on raw form/JSON strings — `"off"`, `"0"`, `"no"`, `""` all silently became true/false wrongly for legacy values | `activeFlag()` string parser (absent/`""`/`false`/`off`/`0`/`no` → false, else true) | `3c5c9b9` | `VendorActiveFlagTest` |
| 6 | Missing vendor raised `Validation` (400) on sub-view lookups | `VendorService.requireExists` → `NotFound` (404) | `ee2e712` | `NotFoundKindsTest` (extended: bills/payments/balance + API 404) |

### Purchasing / canned jobs

| # | Bug / root cause | Fix | Commit | Regression test |
|---|---|---|---|---|
| 7 | Notes-only save nulled the PO due date: blank date field hit the `CASE … ELSE ?` branch with a null date | `due == null` → notes-only UPDATE, date untouched | `62e74c8` | `PurchasingNotesTest` |
| 8 | Canned job mutations accepted any line kind/quantity and didn't verify job existence | kind/quantity validation + existence check | `048d091` | `CannedValidationTest` |
| 9 | Canned list search form posted to `/canned` (splash), silently dropping `q` | form action → `/canned/list` | `f297a87` | `CannedListSearchTest` |

### Work orders / estimates

| # | Bug / root cause | Fix | Commit | Regression test |
|---|---|---|---|---|
| 10 | Closed WO API computed totals itself, drifting from engine rules (Money scale 2 HALF_UP) | per-row `engine().workOrders().displayTotals(conn, woId).grandTotal()` inside `readTx` | `d52c111` | `ClosedWorkOrderApiTest` |
| 11 | Closed WO API list ignored `q`/`page`/`size` and 400'd on bad size | legacy list contract: `q`/`page`/`size`, `ListGrid.size` clamp 1–500 (clamp, not 400), `ResponseStatusException` removed | `9181084` | `ClosedWorkOrderApiTest` |
| 12 | `th:selected="${!tax_exempt}"` threw SpEL `EL1001E` when the odometers row was null (`tax_exempt` only set inside `if (odo != null)`) — path unreachable via current routes (detail() throws NotFound first) but hardening applied | `${tax_exempt != true}` / `${tax_exempt == true}` (null-safe SpEL) | `981c553` | none dedicated — hardening; SpEL semantics verified via jshell, page render covered by suite |

### Parts / inventory / vehicle / labor (scoping + search)

| # | Bug / root cause | Fix | Commit | Regression test |
|---|---|---|---|---|
| 13 | Cross-shop leaks: vehicle history/reminders, part movements, labor employee rollups, on-order receipts read shop-unscoped tables (parts/employees/assets are shared populations — the shop-owned rows must be scoped) | `shop_id` scoping via injected `ShopContext` / `EXISTS` on the shop's work_orders / `sl.shop_id = ?` / `po.shop_id = ?` | `63ead2f` | `ShopScopingTest` (cross-shop leak fixtures on shop 365) |
| 14 | LIKE search didn't escape wildcards: user-typed `%`/`_` got wildcard semantics | `escapeLike` (backslash escape, MariaDB + H2 agree) in `pat()` and `list()` | `062aaee` | `PartSearchWildcardTest` (run-scoped assertions; suite-green twice) |
| 15 | Negative `page` produced negative OFFSET (`(long) page * size`) in 0-based list queries | `Math.max(0, page)` clamp (Customer, AP bills/payments/sublets, Vehicle, Vendor) | `62cd6db` | `ListPageClampTest` |

### External records / duplicates / H2 (experiment mode)

| # | Bug / root cause | Fix | Commit | Regression test |
|---|---|---|---|---|
| 16 | Unique-key violations surfaced as raw `SQLException`/500 — duplicate detection only matched MariaDB 1062 codes, H2 throws 23505 | shared helper `support.SqlErrors.isDuplicate` (1062 + 23505) applied across ZipCode/VehicleCatalog/Vendor/Canned/Employees/Purchasing/Part services | `7f610a8` | `SqlErrorsTest`, `ExperimentModeModulesTest` |
| 17 | External-record-link deletes used multi-table `DELETE rl FROM … JOIN` (MySQL-only) → syntax error on H2 | single-table deletes with bound entity type | `ecdea4f` | `ExternalLinkDeleteTest` (ids made unique for cross-run idempotency in `709f2c6`) |

### Error-kind sweep

| # | Bug / root cause | Fix | Commit | Regression test |
|---|---|---|---|---|
| 18 | "Not found" lookups threw `Validation` (400) across 13+ module sites — wrong kind per the GlobalExceptionHandler contract (NotFound → 404) | NotFound sweep; vendor `requireExists` included | `90f2a16`, `ee2e712` | `NotFoundKindsTest` |

### Templates (owned pages + UPS)

| # | Bug / root cause | Fix | Commit | Regression test |
|---|---|---|---|---|
| 19 | 6 pages dropped the §1 statusbar replace (parts/groups, parts/group-form, parts/usage, system/zipcodes, system/vehicle-catalog, workorder/mileconfirm) | statusbar fragment restored | `fc16c36` | `TemplateSkeletonTest` |
| 20 | `SystemStatusController` referenced `header :: header` / `footer :: footer` — fragments that don't exist (whole-template fallback, title lost) | bare fragment names + header title | `0b4541c` | `SystemStatusPageTest` |
| 21 | Bookshelf browse page served bare (no layout): htmx inert, unstyled | served through `layout/base` | `3355a11` | `BookshelfLayoutTest` |
| 22 | Bookshelf bad file path → 500 | 404/400 mapping | `25495c0` | `BookFileErrorTest` |
| 23 | UPS PMI render POSTs carried no CSRF token (`layout/base` has no csrf metas, no `a2k.js`) → 403 under `AppSecurityConfig` (CSRF default-on; dev passes only because CSRF is disabled there) | csrf `<meta th:if="${_csrf != null}">` + `X-CSRF-TOKEN` header in both UPS templates | `e83f179` | `ExperimentModeModulesTest` |
| 24 | Pager fragment `pager(formId,pagination,count)` — `count` never used; 5 callers computed it; plus 5 orphan templates (four 0-byte: `workorder/open/table.html`, `fragments/table/*`; unreferenced `system/menu.html` with mislabeled `hx-get="/workorders"` "Bookshelf" button) | param dropped + callers updated; orphans deleted | `2849433` (deletions bundled in `8df80c9`) | grep-verified zero refs; page renders covered by suite |

### Test-fixture hygiene (campaign-induced, fixed)

| # | Issue | Fix | Commit |
|---|---|---|---|
| 25 | AR form test not idempotent across runs (persistent DB) | unique receipt reference | `237b403` |
| 26 | External-link delete test not idempotent | unique external ids | `709f2c6` |
| 27 | `ShopScopingTest` labor fixtures had NULL hours → `WoCalculator.requireNonNeg` rejected them inside `EngineWorkorderTest`'s open-list window; wildcard test asserted against accumulated fixtures | legal hours in fixtures + DB repair (6 SCR rows) + run-scoped wildcard assertions | `f5a9b28` |

## CONFIRMED NOT FIXED

- **Orphan UPS page routes.** Nothing links to `GET /internal/pmi/cargo-tractor/page`
  or `GET /internal/pmi/fuel-cart/page`; reachable only by typing the URL.
  Linking them is a product decision (the pages themselves render correctly,
  CSRF fixed in `e83f179`).
- **Plain `href="/…"` (~30) and literal `action="/…"` (13) without `@{}`** in
  owned templates (e.g. `workorder/detail.html` ×9, `home/mainmenu.html:16-27`,
  `system/vehicle-catalog.html`, `canned/detail.html`, `reminders/new.html`,
  `employees/appointments.html`). All targets resolve and no context-path is
  configured, so they work — but they bypass context-relative rewriting, and
  literal actions rely on `a2k.js` injecting `_csrf` on submit (fails without
  JS). Convention deviation; fix opportunistically, not a live bug.

## SUSPECTED

- **Inline titlebars on six adaptive pages** (`customer/pricing.html`,
  `system/pricing.html`, `system/pricing-quote.html`, `inventory/list.html`,
  `workorder/open-tickets.html`, `system/settings.html` use inline
  `<h1/header class="a2k-titlebar">` instead of `titlebar :: tb(…)`). All six
  pair `adaptiveHead` + `errs-adaptive` — a consistent pattern, likely a
  deliberate §1 deviation. Confirm intent before changing.
- **`occurred_at` `"null"` timestamp branch** in module code is unreachable:
  the column is `NOT NULL`, so the defensive branch never fires. Left as-is
  (documented, not removed — harmless).
- **`PoRow.expectedInput` idea** — the PO detail date box renders
  `java.sql.Date` (already `YYYY-MM-DD`, valid for `<input type="date">`);
  the M/d/yyyy formatter is list-only. Verified fine; no change needed
  (the notes-only-nulling bug was service-side, fixed in `62e74c8`).

## HANDOFF (out of domain — forbidden areas)

Engine / common:
- `ArService.java:117`, `ApService.java:196` — duplicate detection matches
  MariaDB 1062 codes only (H2 23505 gap, same class as fixed module-side in
  `7f610a8`).
- `ListGrid` uses `DATE_ADD` (MySQL-only) — H2 experiment-mode incompatibility.
- `GlobalExceptionHandler` — `/internal/api/` JSON-error gap (errors rendered
  as HTML for API paths).
- `EngineVendorsTest.navRegistersVendorsMenu` — stale since `106c45e`: vendor
  menu deliberately reduced to *Vendor Maintenance + Purchase Orders* (AP moved
  under Accounting Detail, kb/07); test still expects `/ap` + `/ap/payments`.
  Update the test expectations.

Shared templates / config:
- `internal/layout/base.html` lacks csrf `<meta>` tags (the reason UPS pages
  needed their own in `e83f179`); also carries `xmlns="http://www.w3.org/1999/html"`
  (legacy artifact, cosmetic).
- `static/css/a2k.css`, `TestEnv.java`, `pom.xml` — untouched per domain rules.

Schema / data:
- `uq_vendor_code` exists in the dev DB but not in `portable-v1.sql` —
  divergence; portable mode won't enforce unique vendor codes.
- ~150 unbalanced legacy entries in the snap20-imported historical population
  cause the two 1-unit trial-balance failures (see below); historical data,
  not test residue.

UPS controllers (Java not owned):
- `CargoTractorGasABController`, `FuelCartAPmiController` hardcode absolute
  PDF/font paths (`/home/irontom10/Downloads/…pdf`) — both PDFs missing on this
  machine; renders depend on them.

Design notes (verified, not defects):
- Pagination base split: module APIs are 0-based (`page` offset), legacy list
  APIs 1-based — both clamp negatives now (`62cd6db`), but the split remains.
- Closed WO API computes totals per row inside one `readTx` (N+1 shape) —
  deliberate: guarantees engine-identical totals; revisit only if the list
  grows large.
- `nextPoNumber` / reclose / estimate numbering use MAX+1 — sequence races
  under concurrency (single-threaded cooperative execution today).
- `CannedJobsService.copyToWorkOrder/copyToEstimate` non-atomic;
  `VehicleService.transfer` non-transactional.

## PRE-EXISTING TEST FAILURES

All six reproduce identically on base `463254d` (verified via throwaway
worktree, since removed). None caused by this campaign; all in the read-only
engine domain or data-dependent. Listed, not fixed:

1. `EngineAccountingTest.trialBalanceBalances` — 1-unit debit/credit imbalance
   across the historical (snap20-imported) ledger population.
2. `EngineReportsHistValidationTest.glTrialBalanceBalancesAgainstHistoricalLedger`
   — same root cause (same population).
3. `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind` — expected 2
   migrated-history rows, got 0 (imported fixtures absent from the local DB).
4. `EngineReportsArMktFixTest.custSourceDocumentsUnmigratedSourceGap` — same.
5. `EngineCustomerTest.importedHistoricalRowsReadable` — NPE at
   `EngineHolder.config:88`: no `stock_locations` row for the active shop in
   the test DB (data-dependent).
6. `EngineVendorsTest.navRegistersVendorsMenu` — stale test (see HANDOFF).

Notes: `BackendApplicationTests` contacts a remote shared DB per DEPLOYMENT.md —
passed in the final run. Final full-suite state: 270 tests, 5 failures +
1 error = exactly the six above.
