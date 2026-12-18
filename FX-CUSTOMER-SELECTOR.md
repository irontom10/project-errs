# FX-CUSTOMER-SELECTOR — EngineReportsCustomerSelectorTest red ambient (10k cap)

Queue item: `fx-fix-customer-selector-cap`. Branch `worker/fx-fix-customer-selector-cap`,
base `783bb81`. Fix commit: `5560b13`. Date: 2026-12-18.

## CONFIRMED & FIXED

**Defect.** `EngineReportsCustomerSelectorTest` red ALONE and at base (deterministic
ambient): `completePopulationMatchesSqlGroundTruth`, `notseenPopulationIncludesNeverServed`
and `newPopulationUsesCustomerSinceWindow` each error with
`Validation "Customer population exceeds 10000 rows; narrow the criteria."` — the
population feed's cap guard biting the shared disposable DB's customer pool.

**Root cause — discrimination result: fixture backlog dominant, on a legitimate
global pool.** Read-only probes of `errs_db_2` (2026-12-18, ~00:20 EST):

- `customers` held 14,683 rows and climbing (~1k/h during verify sessions; 15,205
  minutes later). `customers` has NO `shop_id` — a global pool by design (DEPLOYMENT
  §8; QA-OFFICE QA-2 SUSPECTED, rescope pending).
- **12,175 rows (83%) were leaked `TEST %` fixtures**: this class's seven fixture
  prefixes 440 each (3,080 — 440 class runs since the last wipe), `ARME` 1,400,
  `CUST <uuid>` ~7,695 — other lanes' classes, no per-class cleanup (disposable DB
  tolerates it per CONVENTIONS §6, but it accumulates). Plus 698 NULL-`company_name`
  person fixtures (`Profit Person`, `ApiCustomer`, ...).
- Import core: 2,332 rows with real legacy names (Frito-Lay, Celadon, ...) —
  legitimate, must not be touched (CONVENTIONS §5).
- ALL rows have `created_at` ≥ 2026-12-17 16:51 (last wipe/import), and 12,555 have
  `customer_since IS NULL` → `populationBase()`'s `COALESCE(customer_since,
  DATE(created_at))` fallback puts every one of them in any window around "today".
  That is why even the 10-day `new` window staged 13,200 rows (> cap), and why
  `notseen` (≈ pool minus served-in-window in the fresh test shop) and `complete`
  (whole pool by definition) also staged > cap.

**Cap intent (established).** The guard in `CustomerReportSelectorService.population()`
is a fail-closed export bound — count check and `LIMIT` share
`ReportService.MAX_EXPORT_ROWS` (10,000), "an oversized set is a Validation, never
a silent truncation" — the app-wide per-shop DOCUMENT-export cap. It is not a
fixture contract. It is the wrong fit for staging the unscoped global pool: the
legitimately staged population scales with the whole pool, not one shop's documents,
and the `complete` criterion has no narrowing parameters at all ("narrow the
criteria" is unsatisfiable there).

**Fix — once per defect class, not per test:**

1. `CustomerReportSelectorService` (guard source): dedicated staging cap
   `POPULATION_MAX_ROWS = 100000` (10× the document cap) replaces
   `ReportService.MAX_EXPORT_ROWS` in the count check, the message and the `LIMIT`
   — fail-closed semantics unchanged (count + LIMIT share the bound; no silent
   truncation). `ReportService.MAX_EXPORT_ROWS` itself untouched
   (`ExportLimitUxTest` pin intact). Rationale in the constant's javadoc: QA-2
   rescope pending; when `customers` gains a `shop_id`, populations shrink per shop
   and the headroom simply stops being exercised.
2. `EngineReportsCustomerSelectorTest.newPopulationUsesCustomerSinceWindow`:
   frozen historical window (40–60 days back) with `cNew.customer_since =
   dbToday-50` (`cNewOld` stays at -100). Probed: ZERO ambient `customer_since`
   rows fall in such a window (and NULL-`customer_since` rows fall back to the
   recent `created_at`, outside it) — the staged set is the fixture alone, at any
   ambient pool size. The `complete`/`notseen` criteria are pool-sized BY CONTRACT
   (complete = whole pool; notseen includes every NULL-last-service customer in
   the fresh test shop) and cannot be scoped below any cap — their fixture-safety
   is the staging-cap headroom plus the backlog clean below.
3. Fixture-backlog clean (queue item's backlog branch; disposable DB, run under
   the test lock, one transaction, full RESTRICT-FK closure top-down): deleted the
   12,175 `TEST %` customers and their dependents — 6,382 fixture work orders with
   their children (inspections/results, invoices + invoice_lines, time_entries,
   authorizations/charges/labor/parts/sublets), fixture payment allocations,
   appointments, estimates + lines, contacts/addresses/alts, links, payments,
   reminders. Pool 15,205 → 3,030. Import core (2,332) and the NULL-company rows
   (698, indistinguishable from imported persons — left alone) preserved.
   NO wipe, NO import.

**Regression evidence (red → green).**

- RED, 2026-12-18 00:28 EST, pre-fix, class alone under
  `flock -w 7200 /tmp/errs-tests.lock` (pool still > 10k): `Tests run: 11,
  Failures: 0, Errors: 3` — exactly the three queue-item methods, same Validation.
- GREEN, post-fix, class alone under the lock: `Tests run: 11, Failures: 0,
  Errors: 0`.
- Full suite under the lock: **874 tests, 1 failure, 0 errors** (the failure is
  pre-existing, below). Within it: selector 11/11, `H2GridSqlCompatTest` 14/14
  (populationBase/appendSeen SQL pins — untouched), `ExportLimitUxTest` 2/2
  (export-cap UX pin — untouched).

## CONFIRMED, NOT FIXED

- **`customers` shop-scoping (QA-OFFICE QA-2 SUSPECTED)** — pending product
  decision; the mission forbids re-scoping here. The fix deliberately leaves the
  pool global and gives its staging headroom instead. → HANDOFF.
- **The fixture leak itself** — other lanes' test classes plant fixtures with no
  cleanup (~1k customers/h during verify sessions; ~35.9k shop rows leaked).
  Outside my domain (`src/test/java/net/errs/internal/**`, shared test infra).
  The clean restores headroom; the staging cap's 10× margin absorbs regrowth
  (3,030 vs 100,000). → HANDOFF.

## SUSPECTED

- `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording` failure mode:
  whether the open grid fails on page-1 ordering/pagination (fixture WO not
  rendered) or on the status-wording mapping (token leak). Unconfirmed — the test
  is out of my domain; it fails identically alone and predates my changes (see
  PRE-EXISTING). Note: my clean changed the work-order population (23,008 →
  16,626), but the identical failure at `:142` is documented at bases `c4883e3`
  and `2b0e413` (FX-WO-EDIT.md, FX-BANKING-CW.md), i.e. before the clean, and the
  test plants its own WOs — the clean is not the cause.

## HANDOFF (integrator)

1. **QA-2 (customers shop-scoping)**: once `customers` gains a `shop_id`, selector
   populations become per-shop; `POPULATION_MAX_ROWS` (100k) headroom then goes
   unused and could be re-aligned to `ReportService.MAX_EXPORT_ROWS`. Until then,
   note the product consequence: with the pool unscoped, `Complete Customer List`
   + labels/postcards/datafile errors above the staging cap and "narrow the
   criteria" is unsatisfiable for the `complete` radio (no criteria parameters) —
   the 100k cap makes this a practical non-issue, but the scoping decision should
   close it for good.
2. **Fixture-leak hygiene**: the disposable DB's global `customers` pool grows
   ~1k rows/h under verify sessions (plus ~1 shop per test method — 35,924 shop
   rows). Any pool-sized cap will eventually bite. Options: periodic fixture clean
   (the SQL used here: `TEST %` customers + full FK closure, one tx — reusable
   script pattern at `/tmp/fx-csel-cleanup.sql`), or per-class cleanup in the
   leaking classes (ARME/CUST-style planters). Out of my domain.
3. **698 NULL-`company_name` customers** (person fixtures: `Profit Person`,
   `ApiCustomer`, ...) were left in place — `created_at` was reset by the last
   wipe, so imported persons cannot be distinguished from fixtures. If they are
   fixtures, a future clean can target them by name pattern.
4. `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording` — pre-existing,
   workorder lane's domain (see PRE-EXISTING).

## PRE-EXISTING TEST FAILURES

- `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142` — "open grid must
  render the legacy wording, not a token" (`expected: <true> but was: <false>`).
  Documented pre-existing in FX-WO-EDIT.md (branch 870-run + base `c4883e3`) and
  FX-BANKING-CW.md (base `2b0e413`). Reproduced identically alone under the lock
  on this branch (8 tests, 1 failure, same assertion). Self-contained fixtures
  (`plantWo`); unrelated to this lane's changes (customer-selector service/test).
  Not fixed — out of domain.
- `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169` (known
  time-of-day clock-divergence failure, documented in both reports above) did
  NOT fire in my full-suite run: the run finished 00:29–00:34 EST = same UTC
  date, outside the documented 19:00–midnight divergence window.