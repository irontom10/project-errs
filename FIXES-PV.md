# FIXES-PV — QA feedback on customer pricing pages + vehicles module (branch `worker/pricing-vehicles`)

Base: `224014b` (main, Round QA-7). Final commit: this file. All work
local-only; nothing pushed, merged or rebased by this branch.

Round QA-8 covered the two untouched clusters: the customer pricing
pages (`/system/pricing`, `/system/pricing/quote`,
`/customers/{id}/pricing` + contract prices + matrix tiers) and the
vehicles module proper (list/detail/links/transfer, page + REST
surface). Method: 40-probe read battery + 66-probe write battery
against a live dev-profile instance on port 8092 (loopback only,
CSRF off, permitAll), SQL ground truth on the dev MySQL, fixtures
seeded in-test and deleted in `finally` — never asserted against
ambient data. Pre-fix the write battery failed ~21 probes; 2 of those
were probe-expectation artifacts — the read battery had one of its
own, P-R20 (all three excluded, see "Not defects") — the
rest were confirmed defects, all fixed in `1f7246b`. Post-fix:
40 + 66 probes, 0 fail, 0 leftover fixture rows; full suite 473/473.

## CONFIRMED & FIXED

All six families in one cohesive round commit, per the QA-6/QA-7 lane
precedent: **`1f7246b`** — *fix(vehicle,pricing): edge-validate
asset/link write paths and pricing cost calculator — QA-8 round*.

### 1. F11 (F4-family) — over-width asset fields died as raw truncation 500
`create`, `update` and the create-with-owner path accepted
over-width `unit_number`/`vin`/`serial_number`/`manufacturer`/
`model`/`engine`/`transmission`/`license_plate`/`license_region`/
`color`/`asset_kind` and surfaced the raw data-truncation error as
Invariant 500 (live: V-W3, V-W4, V-W10). One `AssetFields` record now
blankes and caps every field at its DDL width (identical in the dev
MySQL and `portable-v1.sql`); exactly-at-width is accepted. Regression:
`VehicleWritePathTest.oversizedVehicleFieldsAreRejectedAtTheEdge`.

### 2. F12 (F9-family) — garbage dates threw uncaught IllegalArgumentException 500
`addLink`, `transfer`, `endLink` and `createWithOwner` ran
`java.sql.Date.valueOf` on user input (live: V-W8, V-W14, V-W15,
V-W19, endLink `until`). Every date now parses through
`Boundary.date` — labelled 400 at the edge, the QA-6/QA-7 convention.
Regression: `VehicleWritePathTest.garbageLinkDatesAreRejectedAtTheEdge`
(garbage on all four write paths, plus no partial vehicle behind a
rejected create-with-owner link).

### 3. F13 (F7-family) — nonexistent FK references fell through to raw constraint 500
`addLink`/`transfer`/`createWithOwner` with a nonexistent
asset/customer id hit the raw FK violation ("link insert failed"
Invariant 500; live: V-W7, V-W12, V-W17, V-W18). `requireRef`
existence checks now run before any write, mirroring the QA-7
CustomerService convention ("customer not found" / "vehicle not
found", 400). Two atomicity consequences fixed in the same pass:
- `transfer` previously ended every valid link *before* the FK
  failure — a rejected transfer could leave the vehicle with no owner
  link. It is now one `EngineDb.inTx` transaction with references and
  the link-period guard checked before any mutation.
- The POST `/vehicles` create + optional owner link was two separate
  statements — a rejected link (unknown customer, garbage date) left
  an orphan vehicle behind the 400. `createWithOwner` runs both in
  one transaction; the page controller calls it directly.
Regression: `VehicleWritePathTest.missingReferencesAreRejectedAtTheEdge`
(incl. transfer atomicity: links untouched after a rejected transfer).

### 4. F14 — endLink ignored the path asset id (silent no-op / cross-asset write)
`POST /vehicles/{id}/links/{linkId}/end` (page) and the matching REST
endpoint ignored `{id}`: an unknown link id was a silent success
(302/200), and a link belonging to *another* asset was ended
cross-scope. `endLink(assetId, linkId, until)` is now scoped to the
path asset; unknown or foreign links are 404 ("link not found"). Both
controllers updated; `EngineCustomerTest` adapted to the new
signature. Regression: `VehicleWritePathTest.endLinkIsScopedToTheAsset`.

### 5. F16 — link-period CHECK violations surfaced as raw 500, transfer non-atomic
`ck_asset_link_period` (`valid_until >= valid_from`, named constraint
in both `portable-v1.sql` and the dev MySQL) was enforced by neither
`endLink` nor `transfer`: an end date (or transfer date) before the
link start was a raw CHECK violation 500 — live-verified with a
seeded fixture (both probes 500 pre-fix). `endLink` now rejects
`until < valid_from` with a 400; `transfer` rejects a transfer date
that precedes any currently-valid link's start, inside the same
transaction that mutates. addLink already had the string-compare
check; it now compares parsed `LocalDate`s. Regression:
`VehicleWritePathTest.datesCannotViolateTheLinkPeriodCheck` (both
paths 400, link untouched, valid end still works).

### 6. F15 — pricing-page cost calculator accepted invalid cost without a matrix
`/system/pricing?cost=-5` (and over-scale / garbage-adjacent values)
returned 200 whenever no matrix was configured — the bound was only
enforced downstream once a matrix existed (live: P-R10b 200 pre-fix,
400 post-fix). New public `PricingService.validateCost(BigDecimal)`
applies the same `bounded` rule with or without a matrix;
`PricingPageController.index` parses and validates before the matrix
check. Garbage text already 400ed via `Money.parse`; negative and
over-scale values now do too. Regression: `PricingPageEdgeTest`
(MockMvc -5/abc/0.123456 → 400 — `calculatorCostIsValidatedAtTheEdge`;
`validateCostMirrorsEngineBounds`). Legacy transfer parity and the
controller wiring are covered by
`VehicleWritePathTest.validWritePathsStillWork` and
`pageEndpointsEnforceTheEdge`.

## CONFIRMED NOT FIXED (by design)

None — every defect confirmed by the batteries is fixed above.

## SUSPECTED (not confirmed, not touched)

- **Create-vehicle form has no `linkFrom` input** (`vehicle/list.html`
  carries `customerId` only, "Owner customer ID"). The service handles
  a null link start (open-ended owner link), which matches the
  pre-fix behaviour, but whether legacy Autos2000's vehicle-add form
  offered a link-start date was not verified against the corpus.
- **Transfer without a date**: the new owner link is opened with
  `valid_from = NULL` (open-ended) while predecessor links end at
  today. Behaviour preserved verbatim from the pre-fix code, but the
  legacy `frmVehicleTransfer` parity for the blank-date case was not
  re-checked against the corpus.
- Vehicle read paths (search/list/detail/history/reminders, REST
  search/get/history) showed no edge defects in the batteries; the
  history views' shop-scoping was read-only context, not probed for
  cross-shop leakage (out of this lane's write-path scope).

## HANDOFF (out of this lane's scope — not modified here)

- **FK-existence sweep on WO/invoice line-path services**: forbidden
  for this lane per the round constraints; remains for its owner lane.
  The `requireRef` helper added to `VehicleService` follows the QA-5
  (`ad127d4`) and QA-7 conventions and can be mirrored there.
- **Bill detail/adjustments/categories/codes**: sibling lane's
  territory, untouched.
- **Shared chrome** (`templates/internal/fragments/a2k/**`,
  `a2k.css`), migrations, and the portable schema: untouched, as
  required. No migration was needed — the dev MySQL CHECK constraints
  and `portable-v1.sql`'s named constraints already agree.
- QA-8 defect numbering (F11–F16) is lane-local; `QA-OFFICE.md` round
  log is maintained by the qa-office lane and was not appended here.

## Not defects — probe expectations corrected (batteries, not code)

- **P-W9 "matrix decreasing markups"**: decreasing thresholds are
  legal per the pricing page's own template example (`0, 100` then
  `100, 45`); the 302 is correct. Probe expectation fixed.
- **P-W29 "stacked price"**: a contract price legitimately takes
  precedence over the stacked markup — correct contract-over-markup
  ordering, verified live by the follow-up probe P-W30b (stacked
  price renders after contract removal: 10 × (1 + 0.10 + 0.25) =
  13.50 with the post-P-W9 matrix). Probe expectation fixed.
- **P-R20 "quote with cost"**: 400 "No positive fixed price for level
  A; enter a manual price" is the intended business rule when no
  price source is configured. Probe expectation fixed.

## PRE-EXISTING TEST FAILURES

None observed. Full suite `flock -w 7200 /tmp/errs-tests.lock ./mvnw
test`: **473/473 green, 0 errors, 0 failures** (includes the H2
portable suites). New SQL is ANSI-standard (`COUNT`/`UPDATE`/`INSERT`,
`LocalDate` via `setObject`, `CURRENT_DATE`); widths and both CHECK
constraints are identical in the MySQL dev schema and
`portable-v1.sql`. As in the QA-6/QA-7 lanes, the vehicle write paths
themselves are regression-tested on the dev profile (MySQL); the
portable suites cover schema/app boot on H2.

## Sweep evidence

- Read battery: 40 probes, 0 fail (post-fix). Write battery: 66
  probes, 0 fail (post-fix), 0 leftover `QA8PV` fixture rows; SQL
  ground truth cross-checked (asset/customer/link counts).
- Live behaviour flips verified on the running instance before
  battery re-run: garbage-date link POST 500 → 400; `?cost=-5` 200 →
  400.
- Commits (branch `worker/pricing-vehicles`, local only — never
  pushed): `1f7246b` (fixes + regressions), this file (report).
