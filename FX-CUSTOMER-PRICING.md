# FX-CUSTOMER-PRICING — QA probe: customer pricing cluster

Lane: `worker/fx-probe-customer-pricing` · Queue item: fx-probe-customer-pricing ·
Date: 2026-12-17 · Domain: the customer-pricing cluster
(`customer_pricing`, `customer_contract_prices`, `pricing_matrix_tiers` + their
`pricing_levels`/`pricing_decisions` siblings, `PricingService`,
`PricingPageController`, the three cluster templates, cluster tests).
Closes QA-7 OPEN ("unprobed cluster under parts/pricing").

## Headline

**Zero product defects.** The live dev battery (139 probes) passed clean on
first contact, and both committed batteries are green (7/7 dev MockMvc,
1/1 portable H2). No fix commits were owed; the lane's output is the probe
coverage, the two regression batteries and this report. Every edge class
from the canonical reference (F4 width, F7 requireRef, F8 raw-vs-typed
bind, F9 parse) was checked against the cluster and holds by construction
(evidence per class below).

## Surfaces enumerated

Grep of every controller for routes touching the three tables /
`PricingService` / `pricingMatrix` / `contractPrices`:

- `PricingPageController` (`net.errs.internal.system`) — the cluster's only
  page controller; 8 routes (below).
- `net.errs.engine.pricing.PricingService` — the ONLY service holding the
  three tables (write paths `saveProfile`/`saveLevel`/`saveMatrix`/
  `saveContract`/`snapshot`; read paths `profile`/`level`/`matrix`/
  `contracts`/`labor`/`part`/`partNumber`/`decision`).
- No `/api/v1` surface exists for the cluster (page controllers only) —
  the JSON-vs-form 415 rule is N/A here.
- Consumers (OUT of domain, smoke only): `WorkOrderPageController` and
  `EstimatePageController` call `pricing.labor/part/snapshot` for line
  pricing; engine-side conversion/decision coverage lives in
  `EnginePricingPersistenceTest`. Live smoke: `/workorders/17521`,
  `/workorders/17649`, `/estimates` all 200.
- Templates: `internal/pages/customer/pricing.html`,
  `internal/pages/system/pricing.html`,
  `internal/pages/system/pricing-quote.html`. Entry links verified:
  customer detail → "Pricing", parts categories → "Markup matrix"
  (scope=category), vendor detail → "Vendor markup" (scope=vendor),
  system hub → "Pricing & Labor Rates".

## Surfaces probed (verdicts)

| Route | Method | Probes | Verdict |
|---|---|---|---|
| `/system/pricing` | GET | baseline + level select/hidden scope+subject attrs + subjectLabel; level=Z→400, level= (blank)→default A 200; scope=bogus→400; scope=vendor/customer/category missing subject→404; subject=abc→400; cost calculator abc/-5/scale-6→400, cost=10→200 echoes `value="10"`, no preview without a matrix | PASS |
| `/system/pricing/quote` | GET | no customer→400 "Choose a customer"; customerName=zzznomatch→400; kind=bogus→400; missing customer→404; part NOPE→404; cost=abc→400; laborCodeId=abc→400; laborCode=zzznomatch→400; hostile `%`/`<script>`→400 clean; ladder: negotiated→"customer negotiated", level rate→"level default", contract→"contract price", fixed-retail fallback→400 | PASS |
| `/system/pricing/level` | POST | fixed 150→302 + SQL row + page `value="150.0000"`; mode=bogus→400; level=Z→400; rate abc→400; 14-digit rate→400 (bounded 12-digit integer cap); markup-without-matrix→400; markup-with-matrix→302 | PASS |
| `/system/pricing/matrix` | POST | level/customer/vendor/category scopes; not-from-zero / negative / duplicate-threshold / >10000% / 3-field / level=Z →400; blank removes (fixed mode)→302 + SQL 0; blank in markup mode→400 "Switch level to fixed"; vendor/customer missing subject→404 | PASS |
| `/customers/{id}/pricing` | GET | baseline: installed section (migration 013), default A/A selected attrs, empty `value=""` rate attr, empty matrix textarea, "No contract prices."; gates: missing→404, soft-deleted→404, `abc`→400, `-5`→404 | PASS |
| `/customers/{id}/pricing` | POST | B/C/150→302 + SQL row + select/value round-trip; Z/abc/-5/scale-6→400; 12.3450 (at scale)→302 + SQL; blank rate clears→SQL NULL; missing customer→404 | PASS |
| `/customers/{id}/pricing/matrix` | POST | 2-tier save→302 + SQL 2 + textarea round-trip "0, 50"/"100, 25"; six parse/enum edges→400; blank→302 + SQL 0 | PASS |
| `/customers/{id}/pricing/contract` | POST | 12.34→302 + SQL 12.3400 + grid cells; duplicate 20→upsert (1 row, no stale cell); NOPE→404; abc/-1→400; missing param→400; `%`→404; blank price→302 remove + empty state | PASS |

Counts: **139 live probes (R34 read/settings + Q31 quote reads + W70 writes
+ 4 cleanup parity), 139 PASS**, plus 3 supplementary hostile probes
(`' OR 1=1--` name, `%` part number, `'; DROP TABLE customers--` subject →
400/404/400, all clean). App log: zero ERROR lines across the whole
battery; every WARN line is a resolved 4xx contract (plus 2 springdoc
startup notices). Fixtures tagged
FXPROBE/FXPAGE, hard-deleted; DB verified zero residue (customers, parts,
categories and all four shop-363 pricing tables back to baseline 0).

## CONFIRMED & FIXED

None. The battery found no defect in any edge class:

- **F4 (width vs schema)**: every string write is enum-validated
  (`levelCode` A–D vs CHAR(1)) or parsed to a bounded decimal
  (`bounded`: scale ≤ 4, ≤ 12 integer digits — inside DECIMAL(19,4)/
  (10,4) with the ≤10000% markup cap); `partNumber` is an equality lookup
  (an overlong number finds nothing → 404, never truncates). No raw
  string reaches a typed column.
- **F7 (requireRef)**: all three customer write paths run
  `requireSubject("customer")` (existence + `deleted_at IS NULL`) before
  any INSERT; contract part lookup → NotFound 404; matrix vendor/customer/
  category subjects → NotFound 404; level scope enforces subject 0.
  Probed: missing customer→404, soft-deleted customer→404, missing
  part→404, missing vendor subject→404.
- **F8 (raw String vs BIGINT/DATE)**: no divergence candidates — every
  id slot arrives typed through Spring (`long`/`Long` path/query params →
  400 on garbage, probed `subject=abc`, `id=abc`, `laborCodeId=abc`), and
  PricingService binds BigDecimal/long/String only against matching
  columns. The zero-row-hides-F8 rule: quote/write probes all ran against
  seeded fixture rows (customer + part present).
- **F9 (parse through Boundary)**: `Money.parse` (garbage/negative/scale),
  `levelCode`, `parseMatrix` (field count, zero-start, increasing
  thresholds, 0–10000%) all throw Validation → 400 at the edge on both
  profiles; `@RequestParam long` conversions map to 400 via
  `GlobalExceptionHandler`.

## CONFIRMED-NOT-FIXED

None (nothing was confirmed broken).

## SUSPECTED (report-only, no fix this lane)

1. **Partial-form rate clearing** — `POST /system/pricing/level` without
   `laborRate` overwrites the stored rate to NULL (ON DUPLICATE KEY UPDATE
   writes every column; probed: mode=fixed re-save cleared the 150 rate).
   The UI form always submits the field, so the UI path is safe; same
   contract-note class as QA-6's `updateAppointment` finding. Contract-
   shaped, not fixed.
2. **Quote `kind=part` with a blank part number → 404** — the quote form
   leaves `partNumber` optional (labor kind), and an empty submission
   resolves to NotFound "Part number not found" rather than a labelled
   400. Defensible either way; product-shaped, not fixed. (The contract
   form's `partNumber` IS required; missing param there → 400 ✓.)
3. **Blank-rate clearing on the profile form is documented, blank-price
   removal on the contract form is documented** — both render
   "Saved. Existing line prices remain unchanged." Consistent; noted for
   completeness, no action.

## HANDOFF (product decisions + out-of-domain)

1. **Customers are global (carried from QA-2/QA-3 SUSPECTED)** — the
   cluster's rows are shop-scoped (`shop_id` in every PK) but the
   customer reference pool is not: any shop's pricing page can be reached
   for any customer id. Schema/product decision (migration + shared-
   customer semantics), Jesse's call — unchanged by this lane.
2. **Legacy part-group markup bands coexist unreconciled** —
   `PartGroupService`/`part_groups` (legacy tblPartGroup Min1–5 bands,
   parts lane's tree) and `pricing_matrix_tiers` are two markup systems
   with no integration point found. Whether the legacy bands should feed
   the matrix (or retire) is a product decision; out of domain here.
3. **Soft-delete gate matrix (informational)** — only `customers` carries
   `deleted_at` (verified in schema): the customer subject gate rejects
   soft-deleted ids (404), vendor/category subjects have no soft-delete
   state to reject. Consistent; no QA-5-class gap in this cluster.
4. **WO/estimate consumer lines** (pricing snapshot/decision reads on
   line add/convert) belong to the WO/estimate lanes; engine coverage
   exists (`EnginePricingPersistenceTest` asserts contract-price override +
   decision source through `convertToWo`). No findings to hand over.
5. **BankingPageTest cleanup vs migration 0024** (out-of-domain, found
   by this lane's full-suite run): `clearBankingFixtures()` deletes all
   shop-363 `pay_types`, but employee-parity `0024` backfilled legacy
   `employees.pay_type_id` references with FK `fk_employee_pay_type` —
   the delete now violates the constraint and the banking test is
   deterministically red. Fix belongs to the banking/employee lanes
   (scoped cleanup by marker, or NULL-out referencing employees first).
   See PRE-EXISTING FAILURES #2.

## PRE-EXISTING FAILURES

Full suite under `flock -w 7200 /tmp/errs-tests.lock ./mvnw test`:
**838 tests (830 baseline + 8 this lane), 2 failures + 1 error — none in
this lane's classes** (`CustomerPricingPageTest` 7/7 and
`CustomerPricingPortableTest` 1/1 both green inside the full run).

1. `EngineReportsArMktFixTest.mailingLabelsAndPostcardsUseBillingAddress`
   (expected 5 rows, got 0) and `ApPaymentsGridTest.columnFiltersFeedTheSharedPredicate`
   ("dev data has AP payments" false): both assert against **ambient dev-DB
   data** and failed in the full run but are **green on isolated class
   re-runs** (8/8 and 3/3 under the same lock) — transient parallel-lane
   interference on the shared `errs_db_2`, not code defects.
2. `BankingPageTest.emptyStatesRenderWithStatusbarAndLegacyPrompts`:
   **deterministic**, reproduced on isolated re-run —
   `SQLIntegrityConstraintViolation` in `clearBankingFixtures()`
   (`DELETE FROM pay_types WHERE shop_id = 363`). Root cause: the
   employee-parity lane's migration `0024` (`2c79482`, merged the same
   day) added `fk_employee_pay_type` and backfilled 13 legacy
   `employees.pay_type_id` rows (TONY MCLEOD et al.) onto shop-363
   `pay_types`, invalidating the banking test's "every shop-363 banking
   table row is my fixture" assumption. Cross-lane collision in the
   banking lane's test cleanup — **not in this lane's domain, not fixed
   here**; handed off below. No relation to the pricing cluster (this
   lane touched no banking/employee/pay-type rows; fixtures verified
   zero-residue before and after).

## Method

- **Live dev battery** (port 8091, dev profile, shop 363, anonymous
  permitAll): python urllib with a no-redirect opener (every 302 read as
  302, never laundered to 200); cell extraction reads `<input value>` /
  `<option selected>` / textarea text attrs (QA-2 rule), not stripped
  text; negative controls (`zzznomatch`, `NOPE`, blank params) on every
  filter/search surface; SQL-backed exact counts (`docker exec -i
  errs-engine-db mariadb -uerrs -perrs errs_db_2`) before/after every
  write batch and at cleanup; hostile inputs (`%`, `<script>`,
  `' OR 1=1--` shapes) absorbed without 500s. The 8091 instance runs from
  the main checkout — verified byte-identical cluster sources (diff) and
  a class file newer than the last source change before probing.
  Probe script + full log: hermes scratch
  `opencode/fxprobe/probe.py` / `run.log` (139/139).
- **Portable battery** (default profile, in-memory H2):
  `CustomerPricingPortableTest` — `--experiment` launch + setup + skip
  import + app-POST seeding (the EngineOnboardingTest helper pattern,
  CSRF from the rendered pages). Proves on H2: migration-013 installed
  section, profile upsert (`ON DUPLICATE KEY UPDATE`), matrix
  delete+insert in one tx, contract upsert/removal, the quote ladder
  (negotiated → level default → contract → fixed-retail 400), and every
  400/404 edge. Fixtures disposable per launch.
- **Dev twin**: `CustomerPricingPageTest` (MockMvc, `@ActiveProfiles("dev")`,
  shared errs_db_2 gated by the disposable marker) — SQL-seeded fixtures
  per test, hard-deleted in `@AfterEach` (shared DB persists), SQL
  count/row assertions behind every write.
- **Defect discipline**: nothing was red at battery time, so no fix
  commits were owed; the batteries are the regression pin. Commits:
  `23f4032` (tests), this report last.

## COVERAGE

- Live dev: 139 probes (34 read/settings, 31 quote reads, 70 writes,
  4 cleanup parity) + 3 supplementary hostile probes — all PASS; 0 app
  ERROR lines; zero DB residue.
- Tests: `CustomerPricingPageTest` 7/7 (dev), `CustomerPricingPortableTest`
  1/1 (portable H2). Cluster engine/page coverage now: EnginePricingTest
  6, EnginePricingPersistenceTest 1, PricingPageEdgeTest 2 (QA-8/F15),
  + the 8 new.
- Both profiles probed: dev (MySQL 363 live + MockMvc) and portable
  (H2 `--experiment` app-POST battery).
- Full suite under `flock /tmp/errs-tests.lock`: see PRE-EXISTING FAILURES.
