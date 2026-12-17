# FX-VEHICLES — QA probe: vehicles module

Lane: `worker/fx-probe-vehicles` · Queue item: fx-probe-vehicles ·
Date: 2026-12-17 · Domain: the vehicles module — `assets` +
`asset_customer_links` (`VehicleService`, `VehiclePageController`,
`VehicleApiController`), the vehicle catalog admin (`VehicleCatalogService`,
`VehicleCatalogPageController`, four shop-scoped tables), the two list
templates + `system/vehicle-catalog.html`, and the vehicle tests.
Closes the vehicles item under QA-7 ("untouched module").

## Headline

**Zero product defects.** The live dev battery (101 probes) passed clean,
the portable H2 battery is green (1/1), both dev MockMvc batteries are
green (9/9 write-path incl. 2 new, 3/3 grid, 4/4 catalog, 7/7 report-side),
and the full suite is 841 tests with 0 failures and 1 error — the error is
the deterministic pre-existing banking-lane collision documented in
FX-CUSTOMER-PRICING, not in this domain. Every canonical edge class (F4
width, F7 requireRef, F8 raw-vs-typed bind, F9 parse) was checked against
the module on both profiles and holds (evidence per class below). No fix
commits were owed; the lane's output is the probe coverage, one portable
battery, two MockMvc wiring tests and this report.

## Surfaces enumerated

- `net.errs.internal.vehicle.VehicleService` — the only service holding
  `assets`/`asset_customer_links` (read: `gridPage`/`get`/`links`/
  `serviceHistory`/`reminders`; write: `create`/`createWithOwner`/`update`/
  `addLink`/`transfer`/`endLink`).
- `VehiclePageController` — 9 routes: GET `/vehicles`,
  GET `/customers/{cid}/vehicles`, GET `/vehicles/{id}`, POST `/vehicles`,
  POST `/vehicles/{id}`, POST `/vehicles/{id}/links`,
  POST `/vehicles/{id}/transfer`, POST `/vehicles/{id}/links/{linkId}/end`
  (the ninth is the detail-page form family).
- `VehicleApiController` — `/api/v1/vehicles` JSON family (list/get/
  history/create/update/links/link-end).
- `VehicleCatalogService` + `VehicleCatalogPageController` —
  `/system/vehicle-catalog` (4 tabs: makes/models/engines/transmissions)
  + add/delete POSTs per table.
- Data model note: vehicles are rows of the GLOBAL `assets` table
  (no `shop_id`; shop isolation flows through child tables); ownership is
  `asset_customer_links` (kind owner/operator/..., open = `valid_until`
  NULL). Catalog tables are shop-scoped and sparse in the dev DB
  (3/3/6/3 rows — test-fixture scale; DEPLOYMENT expects +228 makes).
- Consumers (OUT of domain, smoke only): workorder `new.html` vehicle
  picker + Add Vehicle link, estimate `new.html` QE picker
  (`EstimatePageController:80`), `InspectionPageController`
  `/vehicles/{id}/safety-inspection`, reports family
  (`VehicleHistoryReport` view/print, `VehicleServiceDueReport`,
  `VehicleTargetingReport`, `VehicleCustomSubReport`), WO
  `changeVehicle` (`WorkOrderPageController:706`). Nav entry:
  `CustomerPageController:52` → "Vehicle Search" `/vehicles`.

## Surfaces probed (verdicts)

Live dev battery, port 8091 (dev profile, shop 363, permitAll), 101
probes, all SQL-backed (`errs_db_2` via the mariadb container):

| Surface | Probes | Verdict |
|---|---|---|
| GET `/vehicles` | baseline 50 rows + pager `ceil(2386/50)`; `page=2&size=10` 10 rows + pager; unknown sort `order=bogus:asc`→400; `order=unit`/`order=:asc`→400; `page=0`/`-1`, `size=0`/`99999`→200 via ListGrid clamp (page→1, size→1..500) | PASS |
| q search | `q=chevrolet` page-1 == SQL count (51, all via manufacturer, ci); `q=zzznomatch`→0 rows + "No vehicles match."; hostile `' OR 1=1--`, `<script>`, `%`, `!`→200 clean; `q=%` wildcard observation (SUSPECTED #3) | PASS |
| sorts/filters | `f_unit=172` window == SQL 10, unit:asc/desc monotonic + mirrors; `f_unit=17288` fixture hit; year range bounds; `f_yearMin>Max`→400; `f_yearMin/Max=abc`→400; `size/page=abc`→400; `f_vin=x'OR'1'='1`→200 (bound) | PASS |
| per-customer `/customers/{cid}/vehicles` | cid=547 page-1 == SQL (50 of 202); title names customer; `f_unit=zzznomatch`→0 rows; unlinked customer→empty state; unknown cid→404; `/customers/abc/vehicles`→400; q box hidden in this mode by design (`gridPage` applies q only when customerId==null) | PASS |
| detail `/vehicles/{id}` | 200; title = unit (17288), never the PK; ownership + service-history + reminders sections; recnav Previous/Next (frmPrevRec parity); unknown→404; voided (soft-deleted) asset→404 and absent from grid rows; `/vehicles/{id}/safety-inspection`→200; `/reports/view|print/vehicle-history?asset=`→200 (acPrintVehicleHistory parity) | PASS |
| POST `/vehicles` create | happy→302 to `/vehicles/{id}` + detail renders unit + open owner link; all-identifiers-blank→400; bogus customerId→400 (F7) + zero orphan assets; garbage linkFrom→400 (F9); unit 101 chars→400 (F4) | PASS |
| POST edit | round-trip (model/plate/year/engine/transmission via `value="..."`); garbage year→400; overlong unit→400 | PASS |
| links | add happy→302 + operator renders; bogus customer→400 (F7); bad kind→400; until<from→400; end happy→302 + SQL `valid_until`; end already-ended→302 overwrite (SUSPECTED #2, recorded); end foreign link→404 (F14 scoping); end before start→400 (F16); end blank→400 | PASS |
| transfer | happy→302: exactly one open owner link to new customer, prior owner ended at transfer date (SQL); bogus customer→400 (F7); garbage date→400 (F9); no date→302 (effective today; new link `valid_from` NULL — SUSPECTED #1); rejected transfers end nothing (one open link preserved); future-dated open link blocks an earlier transfer→400 (guard is a Validation, not a raw CHECK 500) | PASS |
| `?add=true` | global: opens Add Vehicle form; per-customer: form opens with `customerId` prefilled | PASS |
| API `/api/v1/vehicles` | list 200 + default size 25; get one 200; unknown→404; history 200 + links/serviceHistory/reminders; create→201+vehicleId; blank identifiers→400; add link→201+linkId; end link→200; update→200; update garbage year→400 | PASS |
| catalog reads | 4 tabs 200 + grid; `tab=bogus`→400; negative control | PASS |
| catalog writes | addMake→302; duplicate→409; blank→400; 256-char→400 (F4); addEngine/addTransmission/addModel→302; bogus makeId→302 (no FK in either dialect — SUSPECTED #4); delete missing→404; deleteModel/Engine/Transmission/Make→302 | PASS |
| cleanup | FXPV-tagged fixtures deleted in SQL; residue verified 0 | PASS |

Counts: **101 live probes, 101 PASS** (final run after the suite
released the shared DB; the battery is idempotent and self-cleaning).

Portable H2 battery (`PortableVehiclesTest`, 1/1): `--experiment`
launch, `/setup` + import-skip, customers seeded through app-POSTs, then
the full ladder on H2 — create+owner link, detail renders, per-customer
grid, q search + negative control, unknown/`abc` 404/400, edit
round-trip, 101-char year-garbage blank-identifier 400s, link happy +
F7/F9/period edges, end happy/blank/unknown, transfer happy (one open
owner) + bogus/garbage 400s, the JSON API family (CSRF via
`X-CSRF-TOKEN` header — JSON bodies cannot carry form params), and the
catalog (make 409-duplicate, blank 400, engine 51-char cap 400, engine/
transmission adds, 4 tabs, bogus tab 400, delete-missing 404).

Dev MockMvc additions (`VehicleWritePathTest`, 9/9):
`pageEndpointsWireTransferAndEndThroughHttp` (end/foreign-404/transfer
through the form-encoded page routes; a rejected transfer ends nothing)
and `apiSurfaceRoundTripsJson` (the full JSON ladder incl. the 415
form-encoded artifact).

## Edge-class coverage (canonical reference)

- **F4 width**: `assets` widths verified identical between MySQL
  (`information_schema`) and `db/portable-v1.sql` (unit 100, vin 50,
  serial 100, make/model/engine/transmission 120, plate 30, region 40,
  color 50); the service caps hold at the edge on both profiles (unit
  101→400 live AND on H2; catalog make 255/engine 50/trans 64+50 caps,
  256-char make→400 live, 51-char engine→400 H2).
- **F7 requireRef**: every FK-ish write path validates refs before
  writing — create/addLink/transfer with bogus customerId→400 with zero
  orphan rows (SQL-verified); catalog delete-missing→404 (shop-scoped
  `requireExists`). No raw FK violation 500s anywhere in the battery.
- **F8 raw-vs-typed bind**: the grid family runs the identical predicate
  on both dialects (portable battery green); q/EXISTS/column filters are
  bound parameters; numeric filters go through `BigDecimal` with scale/
  precision caps; the ListGrid date upper bound is computed in Java
  (exclusive `< max+1`) — the QA-8/F2 H2-safe spelling; catalog deletes
  are single-table (the H2-incompatible multi-table JOIN form was
  already removed). No divergence observed.
- **F9 parse**: garbage `year`, `linkFrom`, transfer date, `until`,
  `f_yearMin/Max`, `size`, `page` → labelled 400 on page AND API
  surfaces; malformed order → 400. No raw parse 500s.

## CONFIRMED & FIXED

None — zero profile-neutral defects found; no fix commits.

## CONFIRMED-NOT-FIXED

None.

## SUSPECTED (report-only, no fix this lane)

1. **No-date transfer leaves the new owner link undated.**
   `VehicleService.transfer` ends open links at `effective` (today when
   `from` is blank) but inserts the new owner link with `valid_from = d`
   (NULL when `from` is blank) — the ownership history reads non-contiguous
   (old owner ends 2026-12-17, new owner starts NULL). Observed live;
   self-consistent and crash-free on both profiles. Legacy date semantics
   are unknown (the corpus carries only form/control names
   `lstVehicle`/`clstCustomerTo` for `frmVehicleTransfer`), so requiring a
   date or stamping `effective` on the new link is a product call — Jesse.
2. **Ending an already-ended link overwrites `valid_until`.** `endLink`
   has no open-only guard: re-ending a closed link is a 302 that moves the
   end date (observed 2026-06-01 → 2026-07-01). Idempotent re-close vs
   rejection is a product call; the F14/F16 guards (asset scoping,
   period check) are intact.
3. **`q` search does not escape LIKE metacharacters.** `VehicleService`
   builds `"%" + q + "%"` without escaping, so `q=%`/`q=_` act as
   wildcards (matches-all / matches-any). Identical on MySQL and H2 (not
   an F8 divergence), legacy-shaped, and the ListGrid column filters DO
   escape (`ESCAPE '!'`). Low priority; noted for consistency.
4. **Catalog orphans are schema-by-design.** `vehicle_models.make_id`
   has NO foreign key in either dialect (nullable by design;
   `addModel` uses `Boundary.idOrNull`), and `deleteMake` leaves
   referencing models with a dangling `make_id` (they render with a
   blank make). Consistent across profiles, no 500s (nothing to
   violate) — a make-in-use guard or cascade is a schema/product
   decision, not an unambiguous defect.
5. **Per-customer grid includes every relationship kind.** The
   `gridPage` EXISTS clause has no `relationship_kind` filter (javadoc
   says "ownership links"): operator links also surface the vehicle in
   the customer's list. Almost certainly intentional picker parity
   (legacy `frmSelectVehicle` shows the customer's vehicles); recorded,
   not flagged.

## HANDOFF (product decisions + out-of-domain)

1. **`frmVehWizard` (21 corpus refs) has no ERRS counterpart.** The
   legacy guided vehicle-intake wizard vs the ERRS flat Add Vehicle form
   + catalog admin. Parity gap — product decision whether to build.
2. **Legacy appointment-vehicle family unmapped by design**:
   `frmVehicleSub`/`SubAdd`/`SubEdit`/`SubAddAppt`,
   `frmSelectVehicleApt` — ERRS has no appointment module
   (`net.errs.internal` package list). Out of the vehicles lane's domain.
3. **`BankingPageTest.emptyStatesRenderWithStatusbarAndLegacyPrompts`**
   — the deterministic pre-existing failure in this run's suite:
   migration 0024's `fk_employee_pay_type` vs the banking test's
   fixture cleanup (`DELETE FROM pay_types`). Documented and handed off
   in FX-CUSTOMER-PRICING; still red here (841: 0 failures, 1 error).
   Banking-lane ownership; this lane touched no banking/employee/
   pay-type rows.
4. **Catalog delete guards** (SUSPECTED #4) — decide guard-vs-cascade
   before any fix lands.

## Legacy parity map

| Legacy (corpus) | ERRS counterpart | Status |
|---|---|---|
| `acVehicles` (menu) | Nav "Vehicle Search" `/vehicles` (`CustomerPageController:52`) | mapped |
| `acEditVehicle` | `/vehicles/{id}` detail (business-identifier title, recnav) | mapped |
| `acEditVehicleHistory` / `acPrintVehicleHistory` | `/reports/view|print/vehicle-history?asset=` (both 200 live) | mapped |
| `frmVehicleTransfer` | POST `/vehicles/{id}/transfer` (explicit comments: `detail.html:105`, `VehiclePageController:139`, `VehicleService:319`) | mapped |
| `frmSelectVehicle` | workorder `new.html` picker + Add Vehicle → `/customers/{cid}/vehicles?add=true` | mapped |
| `frmQESelectVehicle` | estimate `new.html` picker (`EstimatePageController:80`) | mapped |
| `frmVehicleAdd` | Add Vehicle form on `list.html` (`?add=true` opens; customerId prefilled per-customer) | mapped |
| `frmMakeList` / `frmVehicleAddModelToList` / `frmVehicleEngSub` / `frmVehicleTransSub` | `/system/vehicle-catalog` 4 tabs (explicit comments in service/controller/template) | mapped |
| `frmVehicleDetail` / `frmVehicleRec` / `frmVehicleRecPrevious` | detail page + recnav fragment (frmPrevRec parity) | mapped |
| `frmVehicleAddToList` / `frmVehicleTransNotInList` / `frmVehicleEngineNotInList` | catalog add (add-in-place covered) | mapped |
| `frmWOChangeVehicle` | `WorkOrderPageController:706` → `WorkOrderService.changeVehicle:829` | mapped (WO lane; smoke only here) |
| `frmVehWizard` | — | GAP → HANDOFF #1 |
| `frmVehicleSub*` / `frmSelectVehicleApt` / `frmVehicleSubAddAppt` | — (no appointment module) | out-of-domain → HANDOFF #2 |
| `frmCustomerAddNoVehicle` | customer lane | out-of-domain |

## PRE-EXISTING FAILURES

Full suite under `flock -w 7200 /tmp/errs-tests.lock ./mvnw test`:
**841 tests (838 baseline + 3 this lane), 0 failures, 1 error — not in
this lane's classes** (`PortableVehiclesTest` 1/1, `VehicleWritePathTest`
9/9, `VehicleGridTest` 3/3, `VehicleCatalogGridTest` 4/4,
`EngineReportsVehicleTest` 7/7 all green inside the full run).

1. `BankingPageTest.emptyStatesRenderWithStatusbarAndLegacyPrompts` —
   deterministic, reproduced in the FX-CUSTOMER-PRICING run and here:
   `SQLIntegrityConstraintViolation` in `clearBankingFixtures()` caused
   by migration 0024's `fk_employee_pay_type` (cross-lane collision,
   handed off there; HANDOFF #3 above).
2. The FX-1 ambient reds (`VehicleWritePathTest.
   oversizedVehicleFieldsAreRejectedAtTheEdge`,
   `ZipCodesGridTest.customerAddressFormWiresZipAutocomplete`,
   `EngineJournalTest.concurrentPosters`) and the previous lane's two
   transient shared-DB failures (`EngineReportsArMktFixTest`,
   `ApPaymentsGridTest`) are ALL GREEN in this run — consistent with
   their transient/ambient diagnoses; nothing to attribute here.

## Method

- **Live dev battery** (port 8091, dev profile, shop 363, anonymous
  permitAll): python urllib with a no-redirect opener (every 302 read as
  302, never laundered); cell extraction scoped to the
  `errs-list-body` tbody and reading `<input value>` attrs (QA-2 rule),
  colspan empty-state rows excluded from row counts; negative controls
  (`zzznomatch`, unknown ids, hostile inputs) on every filter/search
  surface; SQL-backed exact counts before/after every write batch and at
  cleanup; fixtures tagged `FXPV` and deleted in SQL at the end (residue
  verified 0); final battery re-run only after the test suite released
  the shared `errs_db_2` (no probe/suite contention). The 8091 instance
  runs from the main checkout — vehicle sources verified
  byte-identical to this worktree (diff) before probing.
- **Portable battery**: `--experiment` launch on port 0, `/setup` +
  import-skip, fixtures through app-POSTs (no direct DB), CSRF token
  scraped per page; JSON POSTs carry `X-CSRF-TOKEN` (header) because
  JSON bodies cannot carry form params.
- **Harness artifacts documented, not defects**: the `/api/v1` family is
  JSON-only — form-encoded POSTs answer 415 (ErrorResponse status
  honored by `GlobalExceptionHandler.handleOther`); a JSON body POSTed
  to a page route is ignored (empty form → 400 validation).
- **F4 width audit**: `information_schema.columns` (MySQL) diffed
  against `db/portable-v1.sql` for `assets`/`asset_customer_links`;
  catalog caps read from `VehicleCatalogService.require/optional` call
  sites and matched to both schemas.
- Probe script lives in the QA scratch space (not committed); the
  committed regression surface is the two test classes below.

## COVERAGE

- `src/test/java/net/errs/portable/PortableVehiclesTest.java` (NEW, 1
  test): the whole vehicles + catalog ladder on portable H2.
- `src/test/java/net/errs/internal/vehicle/VehicleWritePathTest.java`
  (+2 tests, 9 total): page-wiring transfer/end and the JSON API ladder.
- Commit `7bb21c2` — `test(vehicles): portable H2 battery +
  page/API write-wiring coverage (fx-probe-vehicles)`; base `7ce14b6`
  (fx-probe-customer-pricing lane). Local commits only; nothing pushed,
  nothing merged; the main checkout working tree untouched.