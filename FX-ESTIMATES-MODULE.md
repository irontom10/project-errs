# FX-ESTIMATES-MODULE — QA probe: estimates module write surfaces

Lane: `worker/fx-probe-estimates-module` · Queue item:
fx-probe-estimates-module · Date: 2026-12-18 · Branch base: `74096ca`
(main) · Domain: the estimates module — `estimates` + `estimate_lines`
(`net.errs.engine.estimate.EstimateService`,
`EstimatePageController`, `EstimateApiController`,
`EstimateViewService`), the three estimate templates
(`internal/pages/estimate/new|detail|print`), and the new test classes.
Closes the estimates-module item under QA-7.

## Headline

**Six defects found, five fixed in-domain red-green, one dialect
divergence fixed via the portable twin; nothing else on the module is
owed.** The live dev battery (72 probes, `/tmp/probe_estimates.py`,
log `/tmp/probe_run3.log`) passed 66/72 with the 6 mismatches being
exactly the confirmed defects below; every mismatch is now a labelled
400 with a red-green test. The portable H2 twin
(`EstimateWidthPortableTest`) additionally caught a **MySQL-only
multi-table DELETE** in the delete path that 500'd on the default
portable profile — fixed. Full suite: **1000 tests, 1 failure — the
documented pre-existing `EngineWorkorderTest.fullLifecycleWithArPosting`**
(verified identical on pristine `main`; see Pre-existing failures).

Fix commits (all `fix(estimate):`, local only):

| Hash | Defect |
|---|---|
| `ed9dee7` | F9: page-convert `taxRate=abc` garbage → labelled 400 |
| `1038032` | F4: width caps — estimate_number VARCHAR(50), problem/description TEXT 65535 bytes, quantity DECIMAL(18,4), unit_price DECIMAL(19,4) |
| `39f05c8` | F7-class: line description required (NOT NULL column) |
| `926d23b` | test: battery state-machine + edge-class coverage (no product change) |
| `0b36613` | H2-portable delete (multi-table DELETE → single-table IN subquery) + portable twin test |

## Surfaces enumerated

`EstimatePageController` — 9 routes: GET `/estimates`,
GET `/estimates/new`, POST `/estimates`, GET `/estimates/{id}`,
POST `/estimates/{id}/canned`, POST `/estimates/{id}/lines`,
POST `/estimates/{id}/convert`, POST `/estimates/{id}/delete`,
GET `/estimates/{id}/print`.

`EstimateApiController` — `/api/v1/estimates` family: GET list,
GET `/{id}`, POST create, POST `/{id}/lines`, POST `/{id}/convert`
(queue item counted the 3 write routes; list/detail probed as reads).

Engine: `EstimateService` (`createEstimate`, `addLine`,
`applyCanned`, `convertToWo`, `deleteOpen`) — in-domain per precedent
`42dd662`. Consumers touched by probe only: `CannedJobsService.
copyToEstimate`, `WorkOrderService.createWo` (convert target —
out of domain), pricing-decision cleanup on delete.

Data model (SQL ground truth, `errs_db_2` + `db/portable-v1.sql`):
`estimates.estimate_number` VARCHAR(50), `estimates.problem` TEXT
(65535 bytes), `estimate_lines.description` TEXT NOT NULL,
`quantity` DECIMAL(18,4) CHECK > 0, `unit_price` DECIMAL(19,4);
converted WO carries `work_orders.estimate_id`; convert moves the
estimate draft/sent → approved.

## Surfaces probed (verdicts)

Live dev battery, port 8091, shop 363, marker prefix `FPE`,
72 probes, all SQL-backed. Verdict column is post-fix (battery re-derivable
via the committed tests; live app was not redeployed mid-lane):

| Surface | Probes | Verdict |
|---|---|---|
| GET `/estimates` list + `q` filter | 2 | PASS (negative control empty grid) |
| GET `/estimates/new` + QE picker | 1 | PASS |
| POST `/estimates` create | 4 | PASS after `1038032` for width class; blank customerId 400; duplicate 409 |
| GET `/estimates/{id}` detail | 2 | PASS (totals = engine math; unknown 404) |
| POST `/{id}/lines` page | 12 | PASS; **2 defects fixed** (`1038032` widths, `39f05c8` description); blank labor unitPrice → 400 "no configured rate" (see Suspected) |
| POST `/{id}/canned` | 4 | PASS (dup-on-second-apply documented; empty job 400; invalid id 404; approved 409) |
| POST `/{id}/convert` page | 4 | PASS after `ed9dee7` (taxRate=abc 400); twice→409; after-delete→400; zero-line→302 empty WO; **2 HANDOFF gaps remain** (below) |
| POST `/{id}/delete` | 3 | PASS (cascade + audit event; twice→400; converted→409); **H2 500 fixed by `0b36613`** |
| GET `/{id}/print` | 1 | PASS (total band; unknown 404) |
| API list/create/lines/convert/detail | 27 | PASS except the F4 create/lines defects (fixed `1038032`); F8 JSON-number customerId 200; form-encoded 415; F7 refs 400 |
| SQL cleanup | 1 | PASS — baseline restored: estimates 20 / lines 150 / WO-linked 0, zero `FPE` markers (re-verified at report time) |

## CONFIRMED & FIXED

### 1. F9 — page-convert `taxRate=abc` was a 500 (`ed9dee7`)

`EstimatePageController.convert` parsed the tax rate with a raw
`new BigDecimal(form.get("taxRate"))`; garbage leaked
`NumberFormatException` as an Invariant 500 while the API twin already
used `Boundary.moneyOrNull`. Fix: the page path now uses
`Boundary.moneyOrNull(form.get("taxRate"), "taxRate")` — a labelled
400. Profile-neutral. Test:
`EstimatePageProbeTest.pageConvertGarbageTaxRateIs400AtTheEdge`
(red 500 → green 400).

### 2. F4 — width caps on the estimate write paths (`1038032`)

Six over-width shapes surfaced as MySQL 1406/1264 (or H2 strict-length)
Invariant 500s instead of labelled 400s:

- `estimateNumber` 51 chars → VARCHAR(50) overflow;
- `problem` 70000 bytes → TEXT (65535 bytes) overflow;
- line `description` 70000 bytes → TEXT overflow;
- line `quantity` 16 integer digits → DECIMAL(18,4) integer overflow;
- line `unitPrice` 17 integer digits → DECIMAL(19,4) integer overflow.

Fix, all in `EstimateService` (house patterns): `cap(s, 50, …)` for
the estimate number (CustomerService.cap shape), `capText(s, 65535, …)`
counting **UTF-8 bytes** for problem/description (CustomerService.
capText shape), `Money.fitWidth(v, 18, 4, …)` / `Money.fitWidth(v,
19, 4, …)` for quantity/unit_price (HALF_UP to the column scale,
matching MariaDB insert-time rounding; integer-part overflow rejected).
Caps are service-side, so they hold identically on H2 MODE=MySQL and
MariaDB. Exactly-at-width input (50 chars / 65535 bytes / 14 and 15
integer digits) persists in both profiles — asserted in the tests.
Tests: `EstimatePageProbeTest.estimateNumberWidthCapIs400AtTheEdge`,
`problemTextWidthCapIs400AtTheEdge`,
`lineDescriptionWidthCapIs400AtTheEdge` (API + page),
`lineMoneyWidthCapsAre400AtTheEdge` — 4 REDs → green.

### 3. F7-class — line description required (`39f05c8`)

`estimate_lines.description` is NOT NULL; a missing description fell
through to the raw constraint violation → Invariant 500. Fix:
`EstimateService.addLine` rejects a null description with a labelled
400 (same shape `WorkOrderService.addLabor` already enforces for
`work_order_labor.description`). An empty string stays legal — the page
form submits it. Test:
`EstimatePageProbeTest.lineDescriptionRequiredAtTheEdge`.

### 4. H2-portable delete (`0b36613`) — found by the portable twin

`deleteOpen`'s pricing-decision cleanup ran
`DELETE d FROM pricing_decisions d JOIN estimate_lines l …` —
MySQL-only multi-table syntax that the default portable profile's H2
store rejected as a 500, i.e. **estimate delete was broken on the
portable profile entirely**. Fix: standard single-table
`DELETE FROM pricing_decisions WHERE … line_id IN (SELECT …)` — the
ZipCodeService shape, whose comment documents exactly this dialect
trap. No semantic change on MySQL. Test: the whole
`EstimateWidthPortableTest` ladder (red: delete 500 → green).

## CONFIRMED — NOT FIXED (documented semantics, not defects)

- **Canned apply duplicates on second apply.** `copyToEstimate`
  appends; no dedup guard. Legacy `frmCannedSelectQE` shows no dedup
  either (kb corpus); the battery now pins the duplication semantics
  (`cannedApplySemantics`) so a future change is a conscious one.
- **Convert after delete → 400 "unknown estimate"** and
  **second convert → 409** (status guard): both match the kb/08 §4.2
  contract; the ERRS `work_orders.estimate_id` FK is the documented
  improvement over legacy (which had no link back).
- **Zero-line convert → 302 with an empty WO.** Legal (legacy allowed
  converting an empty QE); pinned by test.

## SUSPECTED (observations, no action owed)

- **Blank labor unitPrice on the page → 400 "No configured labor
  rate…"** on dev. Pricing is installed (price_levels 4 rows, shop
  363) but no rate row exists, so the auto-price path refuses —
  expected behavior for an unpriced labor code, not a defect. A part#
  that resolves with an explicit price 302s fine.
- **`validUntil` in the past (2020) is accepted** (302). Legacy QE had
  no expiry enforcement; ERRS parity keeps it. Noted for the record.

## HANDOFF (out of domain — work_orders lane)

Both gaps are on `POST /estimates/{id}/convert` but land in
`WorkOrderService.createWo` / the `work_orders` schema, not the
estimates domain (precedent: the estimates lane does not edit WO
services):

1. **`woNumber` 51 chars → 500.** The page convert passes the form's
   `woNumber` straight to `createWo`; `work_orders.wo_number` is
   VARCHAR(50) and the overflow surfaces as an Invariant. Wants the
   same `cap(...)` treatment the WO lane owes its own create surface.
2. **`taxRate` with 14 integer digits → 500.** Parses fine as
   BigDecimal, overflows `work_orders.sales_tax_rate` DECIMAL(12,8)
   at insert. Wants `Money.fitWidth(rate, 12, 8, "taxRate")` (or the
   WO create's own cap) in the WO lane. Note the estimates-lane fix
   `ed9dee7` made *garbage* taxRate a clean 400 on both paths; the
   *width* class remains 500 until the WO lane caps it.

## Test coverage added

- `src/test/java/net/errs/internal/estimate/EstimatePageProbeTest.java`
  (11 tests, dev profile, docker `errs-engine-db`, marker `FPE`
  fixtures, `@AfterEach` cleanup): the F9 parse, 5 F4 width tests +
  description-required, convert state machine (twice/after-delete/
  zero-line/missing-employee-ref), delete state machine
  (cascade+audit/twice/converted-409), canned semantics
  (apply/duplicate/empty/invalid/approved), read surfaces
  (list+detail+print+API with negative controls and total-math
  assertions), F9 date/money parses, F7 refs, F8 JSON-number bind,
  blank-customer 400, unknown/duplicate ids.
- `src/test/java/net/errs/portable/EstimateWidthPortableTest.java`
  (1 test, `--experiment` launch, app-POST seeding, BankingWidth
  PortableTest pattern): proves the width caps, description-required,
  F9 convert parse and the full write ladder (create → line → detail →
  print → convert → delete) hold on portable H2 MODE=MySQL.
- Browser: `src/test/browser/estimate-form.test.mjs` re-run green
  (23/23 file, node --test).

## Full suite

`flock -w 7200 /tmp/errs-tests.lock ./mvnw test` — **1000 tests,
1 failure**: `EngineWorkorderTest.fullLifecycleWithArPosting`
(expected 200, got 409 at :106).

## Pre-existing failures

`EngineWorkorderTest.fullLifecycleWithArPosting` — documented pre-existing
at lane dispatch. Re-verified twice at report time: alone on this branch
and alone on pristine `main` (main tree) — identical 409-vs-200. The
lane's diff touches only `EstimateService`, `EstimatePageController`
and two new test classes; nothing in the WO/AR path. Not chased.

## Cleanup / hygiene

All probe fixtures used the `FPE` marker and were removed in-test;
DB re-verified at report time: estimates 20 / estimate_lines 150 /
WO-linked 0 / zero `FPE` rows — baseline intact. The sibling lane
(fx-probe-vendor-ap-pages) shares the DB; classes were re-run alone
before each verdict above. No TestEnv/pom/migration/AutosImport files
touched. Commits are local only; nothing pushed or merged.