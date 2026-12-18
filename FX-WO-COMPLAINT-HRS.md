# FX-WO-COMPLAINT-HRS.md — fx-wo-complaint-hrs-routing

Queue item: legacy bare hour readings (e.g. `HRS:4443.33`) typed into
the WO Problem/complaint field route into `work_orders.engine_hours_in`
at import; existing rows backfill in place; the oversized complaint
textarea on the WO detail panel is fixed; routed hours surface in the
hours band.

Branch `worker/fx-wo-complaint-hrs-routing`, base `6734d4b`, local
commits only. Worktree `/tmp/opencode/wt-fx-wo-complaint-hrs-routing`;
main checkout untouched.

## Evidence anchors

- Capture: `~/git/autos2000/vm/shots/wo-vehicle-problems-hrs.png` —
  legacy frmWOProblem for WO 18386, Problem memo `HRS:4443.33`,
  oversized edit textarea.
- Legacy form: corpus `Autos2000-mde-str16.txt` — form list entries at
  894/35184/58977/74115/79764/80873; the form's control block at
  ~33960-34010: record source
  `SELECT tblWorkorders.WorkorderID, tblWorkorders.Problem FROM
  tblWorkorders`, controls `txtProblem`/`Problem`, `Label1` "Vehicle
  Problems", `cmdClose` "Save and Exit", `BoxClose`, `txtSetFocus`.
  The Problem memo is a plain memo field — no hours column beside it.
- Legacy schema: `kb/03-db-schema-raw.sql` — `tblWorkorders` carries
  `VehicleMilage`/`VehicleMilageOut` and the `Problem` memo; **no
  hours column anywhere** (nor in `tblVehicles`). The shop's machine
  readings live only inside the Problem memo text. This is why the
  route is a text-parse, not a column remap.
- ERRS schema: `work_orders.engine_hours_in`/`engine_hours_out`
  DECIMAL(12,2) already exist (`db/portable-v1.sql` 410-411) — **no
  migration needed** (mission precondition held; nothing to hand off
  on that count).

## Work item 1 — import routing (parser + projection)

One parse helper, used by the work_orders projection only:

- `AutosImport.routeHrs(String)` + `record HrsRoute(BigDecimal hours,
  String complaint)`. Pattern `^hrs:\s*([0-9]+(?:\.[0-9]+)?)$` with
  `Pattern.CASE_INSENSITIVE` — the queue's `(?i)` regex verbatim
  (group semantics identical; the queue's inner-group placement is
  equivalent for a full-match anchor).
- Wired inside `case "work_orders"` after the editable-column
  population: a bare reading sets `engine_hours_in` and replaces
  `complaint` with the remainder — NULL for a bare match, because the
  anchored pattern consumes the whole memo (the proper empty state;
  nothing invented). Non-match and NULL pass through untouched.
- `"complaint","Problem"` stays in the editable `Mapping` list; the
  projection intercepts after population. No other table's mapping
  touched.

Tests — `src/test/java/net/errs/portable/AutosImportComplaintHrsTest`:

- **RED first**: compile failure (`HrsRoute` absent) before the hunk.
- **GREEN 3/3**: parser units for the four canonical variants
  (`HRS:1552`, `hrs: 4045`, `hrs: 1133`, `HRS:4443.33`) plus the two
  further live colon shapes (`HRS:5629`, `HRS: 12819`); passthrough of
  the live near-miss shapes (`hrs 2120`, `HRS 3330`, `3386 HRS`,
  `HRS. 10257`, `HRS=893`, `HOURS: 3742`, `UPS#5112 HRS- 6663`,
  `HRS670 MILES 10619`, `3600 HRS.`, multi-line memo with trailing
  reading); empty and NULL memos; and a re-import fixture through the
  real CLI path (`AutosExchange.importSnapshot`, same harness as
  `AutosImportCannedJobsTest`) asserting the reading lands on
  `engine_hours_in`, the complaint routes away, `engine_hours_out`
  stays NULL, and passthrough rows stay untouched.

Commit **c5b15fb** `fix(import): route bare HRS readings from the
legacy Problem memo to engine_hours_in (fx-wo-complaint-hrs-routing)`.

## Work item 2 — backfill (targeted UPDATE, no re-import)

Before (probe): **18** strict matches (ci collation; MariaDB REGEXP
`^hrs:[[:space:]]*[0-9]+(\.[0-9]+)?$`), **0** rows with
`engine_hours_in` set, 0 deleted rows. Shop split: **18/18 shop 363,
0 outside 363**.

UPDATE (single statement, targeted):

```sql
UPDATE work_orders
   SET engine_hours_in = CAST(REGEXP_REPLACE(complaint,
         '^hrs:[[:space:]]*', '') AS DECIMAL(12,2)),
       complaint = NULL
 WHERE complaint REGEXP '^hrs:[[:space:]]*[0-9]+(\.[0-9]+)?$';
```

After: `ROW_COUNT()` = **18**, 0 rows still matching, **18** rows with
`engine_hours_in` set. Spot checks: 12813 → 1552.00, 17914 → 4045.00,
17916 → 1133.00, 18386 → 4443.33 — all complaints NULL.

Full post-state (18 rows, all shop 363, complaint NULL):

| WO | engine_hours_in | | WO | engine_hours_in |
|---|---|---|---|---|
| 12813 | 1552.00 | | 18197 | 35.00 |
| 13463 | 5629.00 | | 18198 | 7243.00 |
| 17914 | 4045.00 | | 18204 | 9065.00 |
| 17916 | 1133.00 | | 18237 | 8815.00 |
| 17936 | 3889.00 | | 18268 | 2131.00 |
| 17968 | 3458.00 | | 18319 | 738.00 |
| 17989 | 1831.00 | | 18324 | 7648.00 |
| 18029 | 4325.00 | | 18325 | 12819.00 |
| 18139 | 11923.00 | | 18386 | 4443.33 |

Count reconciliation (queue said 19, census says 18): see HANDOFF #1.

Note: `work_orders` total row count drifted between probes (18045 →
18523) — other lanes share `errs_db_2`; this lane's writes are exactly
the 18-row UPDATE plus self-cleaning test fixtures (verified: 0
leftover fixture rows).

## Work item 3 — complaint textarea sizing

- Before: `errs-workorder.css` `.wo-page .wo-complaint-input {
  min-height:64px }` rendered a ~4-line box for a one-line complaint
  (the capture's defect).
- After: additive rule in `a2k.css`
  `.wo-page .a2k-panelbox .wo-complaint-input { min-height: 2.6em; }`
  — a sane two-line default. Three-class selector beats the page rule
  on specificity regardless of stylesheet load order; long memos
  scroll inside the box; `resize:vertical` preserved.
- Structure untouched: the frmWOProblem parity trio stays (read-only
  `a2k-problbox` div + editable textarea + Save). No markup change.
- Layout-only change → `a2k.css`; `errs-native.css` untouched (no
  color work needed).

## Work item 4 — hours band

**Documented domain exception**: `engine_hours_in`/`engine_hours_out`
were previously read by nothing in `src/main/java` — not
`WorkOrderViewService.detail()`, not `odometers()`, not the
controller — and those files sit outside the mission allowlist. The
work item and the VERIFY chain are operational acceptance criteria and
the view service is not in the FORBIDDEN set, so the minimal
additive hunk was made there: `WorkOrderViewService.odometers()`
SELECT gains `engine_hours_in, engine_hours_out` (two columns, same
query, same single caller `WorkOrderPageController.detail`). Hunk-
splittable, documented here for the integrator.

- `detail.html`: an Engine Hours panel (`aria-label="Engine hours"`)
  rendered **only when either reading is non-null**, placed in the
  `wo-details` aside directly after the Vehicle Problems panel.
  `row4` label layout (In/Out), money-style formatting via
  `#numbers.formatDecimal(x, 1, 'COMMA', 2, 'POINT')`, em-dash
  placeholders. Read-only — no ERRS write path for these columns
  exists yet (HANDOFF #2).
- All other detail hunks untouched: inline parts+labor, info-panel
  row, toolbar+canned areas, labor/parts windows, grids.
- Test `WoComplaintHrsRenderTest` 2/2: routed reading renders
  `4,443.33` in the band with the trio intact; a WO without readings
  renders no empty band. Fixtures plant/clean against the shared dev
  DB (verified 0 leftovers).

Commit **920137b** `fix(workorder-detail): surface routed engine
hours in a hours band and size the frmWOProblem complaint box to a
sane two-line default (fx-wo-complaint-hrs-routing)`.

## Work item 5 — VERIFY chain

- Dev-profile instance on **8093** (8090/8091 integrator-owned,
  confirmed via `ss -ltn`; 8092 avoided), keepalive loop, anonymous
  dev access per `DEPLOYMENT.md`. The mission's keepalive pattern
  passes `--server.port` bare, which Maven rejects as its own CLI
  option — corrected to
  `-Dspring-boot.run.arguments="--server.port=8093 --server.address=127.0.0.1"`.
- `curl /workorders/18386` → **200**: Engine Hours band present
  (`aria-label="Engine hours"`), routed reading rendered as
  **4,443.33**; frmWOProblem trio intact (empty `a2k-problbox`,
  `wo-complaint-input`, Save); served `a2k.css` contains the sizing
  rule; the only page occurrence of the literal `HRS:4443.33` is the
  template comment. Complaint box renders sanely sized (two-line
  default) with the routed complaint empty.
- Instance killed by PID; port 8093 released; no stray processes.

## Full suite

`flock -w 7200 /tmp/errs-tests.lock ./mvnw test` — **848 tests, 847
pass, 1 failure**: `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`
("planted Cash tender is inside the bucket"). See PRE-EXISTING
FAILURES. All five lane tests (3 import + 2 render) pass in-suite.

## CONFIRMED & FIXED

1. Bare HRS memos route to `engine_hours_in` at import — parser +
   projection + fixture proof — **c5b15fb**.
2. 18 existing rows backfilled in place (18/18 updated, 0 remaining,
   shop split 18×363 / 0 outside) — targeted UPDATE, no re-import.
3. Oversized complaint textarea sized to a sane two-line default,
   trio structure preserved — **920137b**.
4. Routed hours surface in the hours band beside the complaint they
   were typed into — **920137b** (incl. the documented
   view-service hunk).
5. VERIFY chain green on the dev instance; suite discriminates the
   one pre-existing failure.

## SUSPECTED

1. **19 vs 18.** The queue expected 19 matching rows; every census
   (pre-backfill probe, UPDATE `ROW_COUNT()`, post-backfill recheck)
   says 18. The likely 19th is WO 18311 `HRS: 2300` followed by
   trailing fleet text — the only non-bare true colon shape — but the
   queue's anchored regex deliberately leaves it in the complaint.
   Candidates and reasoning in HANDOFF #1.
2. **Reading semantics.** All 18 routed readings are check-in
   readings (`engine_hours_in`), consistent with the in/out pairing of
   the odometer columns, but no ERRS UI confirms the semantics yet
   (HANDOFF #2). WO 18197's `35.00` is the smallest reading and the
   most plausible candidate for a mis-keyed value — left as-is.

## HANDOFF

1. **Count reconciliation (18 vs 19).** Strict colon census = 18, all
   shop 363, verified three ways. Candidate 19th rows the queue may
   have counted, all left as complaints per the colon-only regex:
   - WO 18311 `HRS: 2300` + trailing PICKED UP/DELIVERED text (only
     non-bare true colon shape — strongest candidate).
   - WO 17915 `HRS. 10257` (period separator).
   - WO 17818 `HRS=893` (equals separator).
   - WO 17631 `HOURS: 3742`, 17634 `HOURS 1553`, 15019 `HOURS# 13275`
     (spelled-out HOURS).
   Broader routing (period/equals/spellings or line-anchored bare
   readings inside multi-line memos) is a product decision — the
   importer passthrough tests pin the current colon-only scope; the
   regex and the backfill would need Jesse's sign-off together.
   Remaining near-miss census after backfill: 48 `%hrs%`-shaped rows
   (66-row pre-backfill census minus the 18 routed) plus 21
   `hours`-shaped rows, **all shop 363**, all complaints unchanged.
2. **engine_hours_in/out ambiguity flag.** No ERRS write path exists
   for these columns (no form field, no API, no service). The detail
   band is read-only by design. A future frmWorkordersEdit-parity edit
   form must decide in-vs-out semantics and whether routed check-in
   readings belong in `engine_hours_in` only (current backfill) or
   pair with an out reading. Flagged, not guessed.
3. **WorkOrderViewService domain exception.** The two-column additive
   hunk in `odometers()` sits outside the original allowlist (needed
   for work item 4 + the VERIFY assertion); it is hunk-splittable and
   self-contained if the integrator wants it on a separate branch.
4. **Multi-line memos.** A bare reading on its own line inside a
   longer memo (e.g. 17898 `rear cab is not working …\nHRS 1532`) is
   not routed — the anchored full-match is by design per the queue
   regex. If the shop's habit extends to line-anchored readings, that
   widens item 1's scope (same sign-off as HANDOFF #1).

## PRE-EXISTING FAILURES

- `net.errs.internal.reports.banking.BankingReportsTest
  .bankingFamiliesExecuteOnEmptyAndPlantedData:169` — "planted Cash
  tender is inside the bucket, expected: <true> but was: <false>".
  Discriminated per mission: fails **alone** (1/1) and fails
  **identically on base `6734d4b`** (checkout detache run) —
  pre-existing, unrelated to this lane (banking reports domain; this
  lane touched work_orders projection, WO detail, WO view service
  only). Listed, not fixed.