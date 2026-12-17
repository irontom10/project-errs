# PARITY-WOSAFE.md — round 8 parity lane: frmWOSafeSub
# (Vehicle Safety Inspection) report

Scope: the assigned Autos2000 frmWOSafeSub parity gaps on
`worker/parity-wosafe` (base main cc03da6, commits b4ceede + 5ad41a6 +
this report, never pushed): the inspection-template library (CRUD +
search + SAFETY seed derived 1:1 from the legacy tblWOSafe column
set), the inspection workflow recording inspections + results against
a work order or asset through a template, the 4-row legacy tblWOSafe
import/mapping proof on isolated fixtures, the null-template 400
contract, and the legacy tire-grid/checks surface reachable and
functional in a real browser.

Ownership honored: new `internal/inspection/**` (service + page
controller + three templates), additive entry-point links in
`workorder/detail.html` (Work Order menu) and `vehicle/detail.html`
(toolbar toolbtn), lane tests, and one extension of
`net.errs.portable.H2GridSqlCompatTest`. ZERO edits to
`internal/banking/**`, `internal/system/**`, `internal/reports/**`,
print infrastructure, errs-paper.css, shared a2k chrome, or build
files; a2k.css needed no additions. Read-only use of the
workorder/vehicle services for the WO/asset heads.

Sources read before editing: kb/03-db-schema-raw.sql:1315
(`CREATE TABLE [tblWOSafe]` — the 26-column ground truth), kb/11 +
kb/15 (frmWOSafeSub recorded as an ORPHAN with no mapped main-menu
path), kb/13 (form-menu capture unavailable), and the MDB export of
`~/git/autos2000/autosdata_20260129_044001.mdb` tblWOSafe (exactly
four rows, embedded cell-for-cell in the mapping test). Corpus
cites in template comments: frmWOSafeSub corpus 34710-34760,
frmWorkordersEdit subform corpus 3061.

## Migration decision: NO MIGRATION NEEDED

- The four inspection tables already exist in the baseline
  `db/portable-v1.sql:503-556` (inspection_templates,
  inspection_template_items, inspections, inspection_results) and in
  the dev DB — verified present, zero rows, schema intact. No schema
  change is required by any scope item.
- Migration ownership gate: PARITY-BANKING.md has not landed on main
  (`git log main -- PARITY-BANKING.md` is empty), so 0022+ stays
  gated regardless; this lane consumes no migration number.
- One dev-vs-portable quirk handled WITHOUT migration: the dev DB
  carries `inspection_template_items.line_number` as UNSIGNED while
  portable is signed INT, so `replaceItems` parks surviving line
  numbers at a positive `+1000000` offset instead of the negative
  trick (unique (template, line) preserved at every step; a negative
  park truncated to Invariant on dev — found red, fixed green).
- Documented limitation (baseline schema, not changed here):
  inspection_templates has no shop_id. WO-tied inspections are
  shop-isolated through the work order's shop_id; asset-only
  inspections follow the shared asset population.

## IMPLEMENTED (per-item, hashes + evidence)

### 1. Inspection-template library — b4ceede
- Routes under `/workorders/safety-inspection-templates*`: list +
  search (empty-match state), new/edit editor (parallel item arrays,
  add/remove rows), create, update, delete.
- SAFETY seed ("Vehicle Safety Inspection"): idempotent
  `ensureDefaultTemplate()`, 25 items whose `item_code` values are
  the legacy tblWOSafe column names in column order (RFTread..
  Carwash), kinds number/text per the legacy cells (PSI numeric,
  tread/checks text). Not a migration — seeded lazily on first use.
- Contracts: blank/duplicate code 400/409, unknown template 404,
  delete of a template with recorded inspections 409.
- Tests: `InspectionTemplateLibraryTest` — 7 green (seed mirrors
  tblWOSafe 1:1, search empty state, CRUD round trip, 400/404/409
  contracts). Browser: library render, SAFETY listed with Items=25,
  search empty state, full create/rename/search/delete round trip,
  editor mirrors the column order — see Browser verification.

### 2. Inspection workflow (WO + asset) — b4ceede
- `recordInspection(templateId, workOrderId?, assetId?, notes,
  values)`: blank cells stay blank (no phantom rows), values stored
  typed (text/number); existing WO without an asset is a 400
  Validation (asset_id is NOT NULL in baseline), unknown WO 404,
  foreign-shop WO invisible; detail + history are shop-scoped.
- Entry points (both additive; frmWOSafeSub was a hard-coded subform
  of frmWorkordersEdit, corpus 3061, and kb/13 has no form-menu
  capture): WO detail Work Order menu → "Safety Inspection";
  vehicle detail toolbar → "Safety Inspection" (asset-level record —
  the legacy form was per-WO only; this is the equivalent surface
  against the vehicle).
- Tests: `InspectionWorkflowTest` — 9 green (form render incl.
  legacy surface, record keeps blanks blank, vehicle-only record,
  missing/unknown template 4xx, bad number 400, foreign-shop WO
  invisible, WO-without-asset rejected, delete guards, shop-scoped
  detail). Browser: menu click-through from WO detail, 25-cell form,
  record → saved detail, toolbar click-through from vehicle detail —
  see Browser verification.

### 3. Legacy 4-row tblWOSafe mapping proof — b4ceede
- `InspectionLegacyMappingTest` — 5 green, all on isolated
  R8WOSMAP-marked fixtures (the dev DB is NOT the proof):
  - exact mdb-export rows embedded cell-for-cell (4946/9734/17019
    near-empty: five PSI=0 cells; 17888 populated: tread 12/32×4,
    SpareTread blank, PSI 80×4 + SparePSI 0, BrkF/BrkR n/a, checks
    ok/n/a, ChassisLube blank);
  - PSI-zero rows map to exactly five numeric-zero results;
  - populated row 17888 maps column-for-column: 23 result rows (4
    treads text "12/32", 5 PSI numeric 80/0, 14 checks verbatim
    "ok"/"n/a"), the two blank legacy cells produce nothing;
  - typed rejections (unknown column, missing WO number → 400
    Validation; unknown/foreign-shop WO number → 404 NotFound) leave
    nothing recorded;
  - the dev shop's four real legacy WOs stay untouched (zero
    inspections for the bare numbers; fixture WOs are marked).

### 4. Null-template contract — b4ceede
- The controller parses a blank/non-numeric `templateId` into
  `ErrsException.Validation` (400) so a missing template never
  reaches the raw `inspection_template_id` NOT NULL constraint (no
  500). Tests: `InspectionWorkflowTest.missingOrUnknownTemplateKeeps
  The4xxContract`; browser: form submitted without templateId →
  400 "Validation" page.

### 5. frmWOSafeSub surface in the browser — b4ceede + 5ad41a6
- Tire tread/PSI grid (RFT/LFT/RRT/LRT/Spare) + fluid/battery/brake
  checks (BrkF..Carwash) rendered from the selected template's items;
  SAFETY reproduces the legacy datasheet exactly.
- 5ad41a6 (fix found by the browser probe): `number_value` is
  DECIMAL(x,5), so recorded numbers rendered "80.00000 PSI";
  `stripTrailingZeros().toPlainString()` now shows legacy-style
  "80 PSI". Re-verified 28/28 after the fix.

## Superseded kb/15 rows

- frmWOSafeSub (ORPHAN, "no mapped main-menu path" — kb/11/kb/15):
  now implemented and reachable from WO detail (Work Order menu) and
  vehicle detail (toolbar). Entry-point placement rationale: the
  form-menu capture is unavailable (kb/13), so the surface hangs off
  the WO detail menu exactly like the sibling estimate-revisions /
  worksheet links, and asset-level access is additive.

## Browser verification

- Private dev instance: `127.0.0.1:8099` (dev profile, loopback-only
  enforced, shop 363, dev DB `errs_db_2`), launched detached,
  **stopped before reporting** (port verified free).
- Probe: `~/.hermes/cache/scratch/opencode/errs-browser-parity-
  wosafe.mjs` (Playwright 1.59.1 / headless Chromium, CDP), runner
  `errs-browser-parity-wosafe.sh` seeds the owner/member accounts via
  SQL and cleans every planted row in an EXIT trap; results JSON
  `errs-browser-parity-wosafe-results.json`; screenshots
  `parity-wosafe-shots/` (9 PNG + the debug-detail.html that proved
  the DECIMAL-scale rendering bug).
- **28/28 PASS, zero JS console errors** (favicon 404 filtered as the
  known app-wide delta; no other console entries):
  - authz (5): member sign-in; deny-all member 403 on template
    library, WO form, vehicle form (owner-only bypass via
    is_owner=1);
  - library (4): owner 200 render; SAFETY listed; Items=25; search
    empty state ("No inspection templates match.");
  - crud (5): create → redirect to detail; both items persisted in
    submitted order (Add Item inserts above the trailing blank row —
    probe expectation corrected to match, service order proven);
    update returns to library; search finds the renamed template;
    delete removes it;
  - seed (1): SAFETY editor mirrors the tblWOSafe columns in order
    (25 codes, exact sequence);
  - wo (7): WO detail links the surface; reached **through the Work
    Order menu** (click, not direct URL); all 25 cells render;
    record → `?saved=` redirect; detail shows 23 values (SpareTread +
    ChassisLube blanks stay blank); tread "12/32", PSI "80 PSI",
    checks "ok"/"n/a" verbatim; history lists the inspection;
  - contract (1): missing templateId → 400 "Validation" (never 500);
  - vehicle (4): toolbar link present; click-through; asset record
    saves; values render ("65 PSI" etc.);
  - console (1): zero JS console errors across all pages.
- Legacy row 17888 reproduced cell-for-cell through the live form
  (23 filled cells + 2 blanks) — the browser counterpart of the
  mapping test.

## Test totals and suite evidence

- Lane tests: **26** — InspectionTemplateLibraryTest 7,
  InspectionWorkflowTest 9, InspectionLegacyMappingTest 5,
  H2GridSqlCompatTest 5 (incl. `inspectionSqlExecutesOnH2`: all four
  shared SQL fragments execute on H2 MODE=MySQL — portable proof for
  the new shared-SQL surface).
- Red-green history (locked runs, logs in worktree root): t1 = 21
  tests, 6 failures + 9 errors (fixture helper resolved to the
  `(sql, type, concurrency)` overload → generated-keys error;
  `@RequestParam Map<String,String[]>` bound raw Strings → CCE;
  empty-state assertion hit an HTML comment); t2 compile (Map.of >10
  pairs); t3 = 26 tests, 3F+4E (attoparser rejected the multi-line
  `@{}` ternary → precomputed `formAction`; UNSIGNED line_number →
  positive park offset; probe-side fixture leak); t4 = 26 tests, 1F
  (test passed `item.`-prefixed keys to the service); t5 = workflow
  9/9 green. All fixes verified per increment.
- Full locked suite at the final code state (5ad41a6):
  `set -o pipefail; flock -w 7200 /tmp/errs-tests.lock ./mvnw test`
  → **690/690 green, BUILD SUCCESS, EXIT=0**
  (`logs-wosafe-suite-final.log`). The earlier full run
  (`logs-wosafe-suite.log`, pre-template-fix) was also 690/690.

## Cleanup proof

- R8WOS fixture residue from the failed runs swept from the dev DB
  before the green runs (work_orders/assets/customers/shops/inspections
  all 0 for the marker); verified zero after t5.
- PWOSAFE probe fixtures trap-cleaned on every run; post-run residual
  check: `residual insp=0 tpl=0 users=0` (the intermediate
  `residual insp=2/3` lines print BEFORE the trap fires).
- The dev shop's four real legacy work orders are intact
  (`legacy4=4`, all completed: 4946→56, 9734→1294, 17019→1791,
  17888→2192); the inspection tables hold only the deliberate SAFETY
  seed (1 template, 25 items) — zero other rows.
- Dev instance stopped; port 8099 verified free.

## PRE-EXISTING FAILURES

- None observed in the locked suite (690/690, no skipped-failure
  hiding; pipefail throughout). The favicon 404 remains the known
  app-wide delta (probe filters it; seen in every lane's logs).

## Commits (branch `worker/parity-wosafe`, local only — never pushed)

- `b4ceede` feat(inspection): frmWOSafeSub template library +
  recording workflow (11 files, +2687)
- `5ad41a6` fix(inspection): render recorded numbers without
  DECIMAL scale zeros
- this report — committed LAST