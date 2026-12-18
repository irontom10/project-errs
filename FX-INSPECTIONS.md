# FX-INSPECTIONS.md — QA probe lane: the inspection cluster
# (frmWOSafeSub surfaces), 2026-12-17

Lane `worker/fx-probe-inspections` @ base `fe14eb6` (main): QA-probe the
inspection cluster — template-library CRUD + WO/vehicle inspection
recording — on BOTH profiles, fix unambiguous profile-neutral defects
(F4/F7/F8/F9 families per the defect-classes reference), product-shaped
findings to HANDOFF. Local commits only; never pushed, never merged.

Ownership honored: edits confined to
`src/main/java/net/errs/internal/inspection/**`,
`src/test/java/net/errs/**`, and this report. ZERO edits to
workorder/** or vehicle/** services/controllers/templates, AutosImport,
migrations, `db/portable-v1.sql`, build files, shared test infra, or
other lanes' files; the main checkout was never touched (code identity
with the pre-fix probe target was proven by `diff -r` instead).

Sources read before probing: QA-OFFICE.md rounds QA-1..QA-7 + FX-1
(the mission's OPEN-remainder context), the defect-classes reference
(F4/F7/F8/F9 shapes + RED patterns), PARITY-WOSAFE.md (the lane that
built the cluster), the frmWOSafeSub corpus anchors re-verified live
(corpus 34710-34760, Page114, the tblWOSafe 25-column set).

## SURFACES PROBED

Ten routes on `InspectionPageController`: library list + search, new,
editor, create, update, delete; WO form GET/POST; vehicle form GET/POST.

### Dev profile (live MySQL `errs_db_2`, shop 363)

- Pre-fix battery on the supervised 8091 instance (inspection code
  proven identical to this worktree by `diff -r` before use):
  **46 checks → 43 pass, 3 fail** — one real defect (below) and two
  probe artifacts (chased to ground, recorded below).
- Post-fix re-verification on a dedicated loopback worktree instance
  (port 8092, dev profile, detached; **stopped before reporting**, port
  verified free): **47/47 pass**.
- Battery coverage: library list + SAFETY seed (Items=25); q-search hit
  + negative control (`q=zzznomatch` → empty state, SQL-backed: exactly
  one SAFETY row); CRUD round trip (create → editor → update → renamed
  search → delete → gone from search); 404 on edit/delete/update of an
  unknown id; 400 empty code; 409 duplicate code; the F4 width ladder
  (exactly-at-width 100/200/100/200/30 accepted → 302; 101/201/201/31
  → 400 on every field); WO form 25-cell legacy surface under explicit
  SAFETY selection; WO record → `?saved=` detail (text "12/32", number
  "80 PSI", "ok"/"n/a" verbatim, blank cell stays blank, notes
  round-trip); re-save → fresh record, no 500; templateId missing /
  garbage / unknown → 400 / 400 / 404; unknown WO/vehicle → 404;
  garbage path ids → 400 (type mismatch); `?template=` / `?inspection=`
  garbage → 404; delete-template-with-inspections → 409; item-removal
  guard on a referenced item → 409; vehicle record + shared asset
  history; results ladder (boolean checked renders "yes", choice
  renders its value) with both guards; number overflow → 400 post-fix.
- SQL ground truth: baseline counts before/after (templates 1, items
  25, inspections 0, results 0); schema-width parity via
  information_schema vs `portable-v1.sql`; MariaDB 11 DECIMAL overflow
  behavior measured directly (15 integer digits accepted, 16 → error
  1264, scale silently HALF_UP-rounded on both engines).

### Portable profile (in-memory H2, `--experiment`)

- `PortableInspectionsTest` (new, commit `8779980`): the full module
  battery on H2 — setup → import-skip; app-POST seeding (customer,
  vehicle, WO); SAFETY seed idempotent (25 items, repeat open, same
  row set); search hit + negative control + escaped-wildcard probe
  (`q=%` matches nothing literally); CRUD round trip WITH item reorder
  (the diff-and-replace `+1000000` park on signed H2 INT line_number —
  submitted order wins); WO record ladder (text/number/blank; blank
  cells stay blank — the saved detail carries exactly the submitted
  result cells); re-save; vehicle record + WO-tied record both visible
  in the shared asset history; boolean/choice ladder; delete + item
  removal guards → 409; F4/F7/F9 edges incl. the overflow → 400 (the
  H2 22001 path), missing/garbage/unknown templateId, WO-without-asset
  → 400; unused-template delete round trip.
- `H2GridSqlCompatTest` (14 tests, incl. `inspectionSqlExecutesOnH2`):
  all four shared SQL fragments execute on H2 MODE=MySQL.
- F8 rule honored: every filter/binding probe ran WITH fixture rows
  present (SAFETY seed + app-created templates), never zero-row. The
  search needle binds as String on both profiles — no divergence found.
- Engine numeric parity measured directly (jdbc:h2:mem MODE=MySQL vs
  MariaDB 11): `1.123456789` → HALF_UP 5-dp on both; 15-digit integer
  part accepted on both; 16-digit integer part rejected on both (1264 /
  22001) — the overflow defect below is profile-neutral by measurement.

## CONFIRMED & FIXED

### F4-family — recorded number overflow reached DECIMAL(20,5) as
### Invariant 500 — commit `5867222`

- **Symptom:** an item value with 16+ integer digits (or an exponent
  form like `1E+30`) → MySQL 1264 "Out of range value for column
  'number_value'" / H2 22001 → `ErrsException.Invariant` → HTTP 500.
  Reachable from any inspection form (pasted PSI values, fat-fingered
  digits, scientific notation). Live-confirmed on dev before the fix
  (log reference 5239a62c); H2 path confirmed by measurement.
- **Fix:** `InspectionService.insertResult`'s number branch now routes
  through `Money.fitWidth(value, 20, 5, "item <code>")` — the house
  helper ("overflow is Validation, never a database Invariant";
  exactly-at-width stays accepted, the QA-3 contract). The fitted
  value is what both engines would have stored anyway (scale rounding
  is HALF_UP on both, measured).
- **RED:** `InspectionWorkflowTest.numberValueOverflowKeepsThe400-
  Contract` — 16-digit positive, `1E+30`, and negative overflow each
  → Validation 400 with no partial inspection left behind, and
  exactly-at-width (15 digits) still accepted and stored verbatim.
  (The RED run's second failure was probe residue in the shared dev DB
  flipping the form's default template selection — artifact #1 below,
  resolved by DB cleanup, not by the fix.)
- **Live re-verification:** 8092 battery — overflow now a 400
  Validation page; full battery 47/47.
- **Portable:** the same 400 contract pinned in
  `PortableInspectionsTest` (the H2 22001 path).

## CONFIRMED-NOT-FIXED

None. Every other probed contract held on both profiles:

- **F4 string widths:** schema widths verified identical across both
  profiles (code 100, name 200, item_code 100, label 200, value_kind
  20, unit 30, condition_code 30); the service's string caps already
  exist and were probe-verified (400 at max+1 on every field,
  exactly-at-width accepted). The choice path caps at 30
  (condition_code width), text at 255 (service convention over TEXT).
  No gap found.
- **F7:** existence contracts verified on both profiles — unknown
  template/WO/vehicle → 404, missing templateId → 400, WO-without-
  asset → 400. No raw FK 500 path.
- **F8:** search binds the needle as String on both profiles;
  fixture-seeded H2 probes clean (escaped LIKE included). No
  divergence.
- **F9:** templateId parse → Validation 400; garbage numbers → 400.
  No 500 path remains anywhere in the cluster.

## SUSPECTED

None beyond the HANDOFF list below.

## Probe artifacts chased to ground (NOT product bugs — do not re-chase)

1. **Default-selection hijack** (caused 2 of the 3 pre-fix failures):
   the recording form defaults to the first ACTIVE template in
   `ORDER BY t.code` order (`InspectionPageController` lines 188-189,
   `InspectionService` line 145). The probe's own fixtures (code
   `F`×100 and `FXQAP2`) sort before "SAFETY" and became the default
   selection, so the 25-cell assertion saw the fixture's single item.
   With explicit `?template=<safetyId>` all 25 legacy cells render.
   The policy itself is a product question → HANDOFF #2.
2. **Vehicle history shows WO-tied inspections:** the "No inspections
   recorded yet." assertion on the vehicle form failed once a WO-tied
   record existed for the same asset — legitimate: asset history
   includes the asset's WO-tied inspections. Correct behavior; probe
   expectation corrected.

## HANDOFF (product-shaped — not fixed unilaterally)

1. **Legacy tblWOSafe import is not wired.**
   `InspectionService.mapLegacyWOSafeRow` (line 651) has no caller
   outside the inspection package: the 4-row legacy mapping is proven
   on isolated fixtures (`InspectionLegacyMappingTest`, PARITY-WOSAFE
   §3) but AutosImport never calls it. Import wiring is
   AutosImport-lane scope (forbidden here).
2. **Default template selection policy.** The form picks the first
   ACTIVE template in code order; any active template whose code sorts
   before "SAFETY" hijacks the default surface (observed live).
   Product decision: prefer the SAFETY seed, the last-recorded
   template, or keep alphabetical-first?
3. **Dead model attribute.** `InspectionPageController` line 204 sets
   `defaultTemplate` (true when the selected template is SAFETY); no
   template consumes it. Wire it (e.g. a picker badge) or drop it.
   Cosmetic.
4. **inspection_templates has no shop_id** (carried from PARITY-
   WOSAFE's documented limitation): the library is global across
   shops; WO-tied inspections are shop-isolated through the WO;
   asset-only inspections follow the shared asset population. Schema/
   product decision.
5. **Re-save creates a new inspection.** The baseline schema has no
   per-WO/per-asset unique key; a second save records another row
   (pinned as contract in both batteries). Update-in-place semantics
   would be a schema decision.

## PRE-EXISTING FAILURES (not this lane)

Locked full suite at the final code state:
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test` → **852 tests,
2 failures** (log `/tmp/opencode/fx-insp-suite-final.log`, EXIT=1).
Both failures reproduce in isolation AND at the lane base `fe14eb6`
(temporary detached worktree, same lock, removed after) — pre-existing,
unrelated to the inspection cluster:

- `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording` — "open
  grid must render the legacy wording, not a token" (fx-wo-status-
  parity lane surface, workorder/** — outside this lane's ownership).
- `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlanted-
  Data:169` — "planted Cash tender is inside the bucket" (banking
  lane; already flagged pre-existing by the fx-wo-detail-grids-display
  lane at suite 846).

The inspection cluster itself: **37/37 green** in isolation
(InspectionTemplateLibraryTest 7, InspectionWorkflowTest 10,
InspectionLegacyMappingTest 5, H2GridSqlCompatTest 14,
PortableInspectionsTest 1).

## Cleanup proof

- Dev DB baseline restored and re-verified after every run:
  templates=1 (SAFETY), items=25, inspections=0, results=0. Probe
  fixtures (FXQAP*, the width fixture, the ladder template) were
  removed via the app's own delete route plus a SQL sweep; the dev
  shop's four real legacy WOs (4946/9734/17019/17888) were only read.
- The dedicated 8092 instance was stopped before reporting; port
  verified free (only the supervised 8090/8091 instances remain).
- Probe script and suite logs live outside the repo
  (`~/.hermes/cache/scratch/opencode/fx-inspections-probe.py`,
  `/tmp/opencode/fx-insp-suite-final.log`); the repo tree carries only
  lane code and this report.
- The temporary base-check worktree was removed (`git worktree
  remove`).

## Commits (branch `worker/fx-probe-inspections`, local only — never
## pushed)

- `5867222` fix(inspection): cap recorded numbers at DECIMAL(20,5)
  via Money.fitWidth — 16+ integer digits were MySQL 1264 / H2 22001
  Invariant 500, now Validation 400; exactly-at-width stays accepted
  (fx-probe-inspections)
- `8779980` test(inspection): portable H2 battery — SAFETY seed,
  template CRUD + item reorder park, WO/vehicle record ladders, usage
  guards, F4/F7/F9 edges incl. the DECIMAL(20,5) overflow 400
  (fx-probe-inspections)
- this report — committed LAST

Lane diff vs base `fe14eb6`: 3 files, +405/−1
(`InspectionService` +10/−1, `InspectionWorkflowTest` +44,
`PortableInspectionsTest` +351 new).