# FX-TIMECLOCK — queue item fx-import-timeclock-payroll

The legacy time-clock/payroll family into ERRS AutosImport:
`tblEmpTimeClock` (151 rows), `tblWOLaborEmpTime` (674),
`tblEmpTransType` (6), `tblPRPayType` (11). Employee-identity and
clock-semantics calls are Jesse's (RECOMMENDATION only); this lane
implements the projections the legacy data and query corpus already
establish. Branch `worker/fx-import-timeclock-payroll`.

## CONFIRMED & FIXED

### 1. tblPRPayType — already mapped (mission item closed by audit)

`payTypes()` (AutosImport.java) lands tblPRPayType into `pay_types`
(migration 0022) and the employee-parity lane 0024 wires
`employees.pay_type_id` through it (frmEmployees Pay Type combo,
`~sq_cfrmEmployees~sq_ccboPayTypeID`). Live import on the research
MDB prints `tblPRPayType: 11 mapped, 0 retained only in source` —
nothing was owed.

### 2. tblEmpTimeClock -> time_entries (new dedicated `clockPunches()` block)

**Semantics, established from data + corpus (not assumed):** every
legacy row is ONE worked interval, not an event pair. The four
punch-query surfaces all compute the duration per row —
`IIf(IsNull(Clockout),0,dhMinutes(Clockin,ClockOut))` (corpus:42987/
43039, frmEmpSumAll/frmEmpSumEmp) and qryEmpPunches lists the raw
Clockin/ClockOut cells (corpus:15277) — never branching on
TransTypeID. frmEmpClockInOut is the shop clock ("Employee was Clock
In at / Clock OUT at", corpus:78555-78595). The four time cells
(Clockin/ClockOut/StartTime/StopTime) are time-only on the Jet epoch
day 1899-12-30 (OLE date zero; both corpora's census: every cell's
date part is the epoch) while TransDate carries the real calendar day
at 00:00 — so the punch moment is `TransDate day @ cell time`
(`punchMoment()`); a cell that already carries a real day wins
verbatim (defensive).

- `started_at`/`ended_at` = the reconstructed pair; a null ClockOut
  keeps `ended_at` NULL (the legacy `IsNull(Clockout)` open-punch
  shape; the app's own `EmployeesService.punch()` session rows carry
  `entry_kind='shift'` — the same session semantics, and the kind
  `ck_time_entry_kind` allows).
- Employee resolution is the importer's exact employee-code map
  (`ref("employees", EmployeeID)`). Every legacy punch query INNER
  JOINs tblEmployees ON EmployeeID = EmployeeId, so legacy hid the
  unmatched free-text codes exactly as those rows stay in source here
  (`time_entries.employee_id` NOT NULL).
- A ClockOut before Clockin stays in source rather than tripping
  `ck_time_entry_order` mid-transaction (research: LineNo 20, E8);
  clamping or swapping would fabricate data.
- A null TransDate (or null Clockin) stays in source: the day is
  unrecoverable from epoch cells (research: LineNo 166, an 8-second
  interval with no date).

**Live verification** (research MDB, scratch `--import-mdb` CLI run —
shop 363 was NOT touched): `tblEmpTimeClock: 140 mapped, 11 retained
only in source`. The 11 reconcile exactly: 9 unmatched SHANE rows +
1 null TransDate (LineNo 166) + 1 inverted (LineNo 20). Landed
profile: all 'shift', span 2002-10-07…2023-02-24, zero epoch-day
garbage.

**F10:** structurally safe — `time_entries` carries no non-PK unique
key (the FX-IMPORT-DEDUP sweep), so nothing can reject a repeated
interval mid-transaction; exact-duplicate intervals land both (pinned
by the test's L1/L7; the research duplicate groups — LineNo 2/5, 3/6,
4/7 — are SHANE rows, retained by the employee rule, not by
dedup), as legacy's non-DISTINCT queries showed both. No
`external_record_links` entries (the labor_track_types/part_groups
precedent: `AutosExchange.sync()` only walks the TABLES mappings, so
a punch link would have no consumer).

### 3. tblWOLaborEmpTime -> time_entries (same block)

frmEmpClockInOutWO clocks labor against a WO line, looking the table
up by WOLaborID+EmployeeID (corpus:78589); WOLaborID is
tblWOLabor.LaborID (frmEmpClockInOutWOY lists the WO's lines,
corpus:78595). Mapping:

- WOLaborID resolves to an imported line -> `entry_kind='labor'` with
  `work_order_labor_id` AND the line's `work_order_id` (EmpPunches-
  Report's woNumber and WorkForDayReport's JOIN read through
  `work_order_id`; the line and entry are asserted consistent).
- WOLaborID 0 (the standalone shop punches — research: 125 rows) or a
  dangling id (58 rows, the line was deleted after punching) ->
  `'shift'` unlinked: the punch is real data (the person worked), the
  dangling-ref-tolerated rule (the work_order_parts WOLaborID shape).
- Notes -> `notes` (research: 15 rows carry them — "PTO AND PARTS",
  "AIR FILTERS", …).
- ClkHrs stays out — source gap, see RECOMMENDATION R3.
- Null StartTime / null TransDate / inverted StopTime stay in source
  (same NOT NULL / `ck_time_entry_order` rules as the clock table).

**Live verification:** `tblWOLaborEmpTime: 586 mapped, 88 retained
only in source`. The 88 reconcile exactly: 31 unmatched employee
codes ('1','2',GMG,JAS,JCF,JEP,Luke,TST,null) + 55 unrecoverable
start day (53 null StartTime — including the 9 all-null junk rows —
plus 2 null TransDate) + 2 inverted (StopTime before StartTime).
Combined landed profile: 726 time_entries — 442 'labor' (every one
WO+line linked; 420 closed, 22 open) + 284 'shift' (272 closed, 12
open); 13 notes carried; zero epoch garbage.

### 4. RED test -> GREEN

`AutosImportTimeClockTest` (portable H2, jackcess fixtures mirroring
the research census dispositions: epoch time cells, open punch,
unmatched SHANE/GMG, inverted interval, null TransDate, null
StartTime, all-null junk, exact duplicate, WOLaborID 0/dangling/
resolves, real-day cell, the tblEmpTransType enum). Verified RED
(`expected: <7> but was: <0>`, both tables printing "retained only in
source") before the implementation; GREEN 1/1 after.

## RECOMMENDATION (Jesse's calls — not implemented)

### R1. tblEmpTransType — no ERRS table (recommend: keep as-is)

The fixed 6-row enum (Clock In/Out, Clock In/Out Lunch, Clock
In/Out Break) is display-only in legacy: the reports join it for the
TransType text (corpus:82502) and every duration computation ignores
TransTypeID (uniform per-row dhMinutes). ERRS `entry_kind`
(labor/shift/break/other) already covers the semantics; a new table
or migration would be dead weight. The import summary honestly prints
`tblEmpTransType: 6 retained only in source` (the tblAPDetail
precedent — deliberately NOT added to the dedicated set). Research
data carries only TransTypeID 1/2; if a shop's punches ever use the
lunch/break rows, the follow-up is a TransTypeID->entry_kind branch
in `clockPunches()` — a semantics call, so not implemented here.

### R2. Free-text clock IDs — keep exact-code resolution (recommend: no fuzzy matching)

Unmatched codes: SHANE (9 TC rows), '1'/'2'/GMG/JAS/JCF/JEP/Luke/TST
(31 WE rows). The dev-DB probe found NO exact or case-insensitive
employee match for SHANE/JAS/Luke/'2' (643 rows, 167 distinct codes —
note the dispatch said 618; minor discrepancy, flagged). Legacy's own
tblWOLabor carries the same free-text IDs (SHANE ×16, TONY ×1454)
that never resolved, and legacy's INNER JOIN hid the punches from
every report — NULL/unlinked is the established legacy-tolerated
disposition. If the owner wants those punches attributed, the fix is
data entry in legacy (real EmployeeIds), not importer heuristics; a
fuzzy rule would silently mis-attribute time.

### R3. ClkHrs — source gap (recommend: never import)

ClkHrs disagrees with its own row's interval on 75 of 577 checked
research rows (LineNo 85: 12:00->13:14 stored as 13.25 h; LineNo 80:
an inverted interval stored as 0.0; LineNo 105: 1 second stored as
13.85 h). It backs the clock form's footer total (`=Sum([ClkHrs])`,
corpus:33420), not a trustworthy measure. ERRS derives minutes from
the interval (EmpPunchesReport TIMESTAMPDIFF). If payroll ever needs
the legacy hours figure, it is an export question, not an import.

### R4. Inverted intervals — stay in source (recommend: accept)

3 rows (1 TC + 2 WE) end before they start — cross-midnight shifts or
data entry. `ck_time_entry_order` forbids them in ERRS; representing
them would mean splitting at midnight (a schema/semantics change) or
clamping (fabrication). Leaving them in source is lossless.

## CONFIRMED NOT FIXED

None. Every confirmed item is either fixed above or routed to
RECOMMENDATION as a Jesse call; nothing was confirmed and dropped.

## SUSPECTED (report-only)

- **40 WE rows where the punch's EmployeeID differs from the linked
  WO labor line's EmployeeID** (of 491 resolvable WOLaborIDs). Legacy
  frmEmpClockInOutWO looks up by WOLaborID+EmployeeID, so a mismatch
  hides the punch under that line's employee filter; the row itself
  exists either way. The importer links by WOLaborID (the FK linkage)
  and attributes the time to the PUNCH's employee (the row-faithful
  reading: that person's card opened that line). What would confirm:
  the legacy VBA for the form's clock buttons (not in the string
  corpus) or owner knowledge of the shop's habit.
- **3 of 5 research TransTypeID=1 rows carry a ClockOut** — the
  clock-in form's "update the last open row" shape does not fully
  hold (manual close or row reuse). No action: the interval reading
  treats every row uniformly, as every legacy query does.
- **WE's 9 all-null junk rows** (WOLaborID=0, E1, everything else
  null — LineNo 94/98-101/107-109/157): form rows saved without a
  punch. They stay in source; if they are pure junk, legacy cleanup
  is the fix, not importer filtering.

## HANDOFF (integrator / other lanes)

1. **Shop 363 fills on the owner's next Wipe & Import** — the family
   was never retro-filled (mission rule); no backfill code exists.
2. **No time-clock capture UI** — ERRS has no punch-entry screen yet
   (`EmployeesService.punch()` writes session rows; EmpPunches-
   Report/WorkForDayReport read `time_entries`). Imported punches are
   report-visible immediately; new-punch capture is a product lane.
3. **Export path** — a post-import `time_entries` change would block
   `--export-mdb` ("Unsupported changes"), same as every business
   table; punches are read-only in ERRS today, so no exposure.
4. **Do not "fix" the `tblEmpTransType: 6 retained only in source`
   summary line** without resolving R1 — it is the honest state
   (tblAPDetail precedent).
5. **F10 discipline** — `clockPunches()` is structurally F10-safe
   (no non-PK unique key on time_entries). If a future migration adds
   one (e.g. a dedupe key), the block needs a seen-set first — the
   FX-IMPORT-DEDUP binding method (confirm with a real-data RED
   fixture before guarding).

## PRE-EXISTING TEST FAILURES

Branch run under `flock -w 7200 /tmp/errs-tests.lock ./mvnw test`:
**872 tests, 2 failures + 3 errors** (this lane adds 1 test, green).
Clean-tree control at base HEAD `8399212` (lane changes stashed):
**871 tests, the same 2 failures + the same 3 errors** — all five
proven pre-existing and unrelated (none touches AutosImport):

- `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`
  ("planted Cash tender is inside the bucket") — failure; documented
  in FX-WO-EDIT.md / FX-WO-COMPLAINT-HRS.md / FX-SYSTEM-UTILS.md /
  FX-REMINDERS.md.
- `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142`
  ("open grid must render the legacy wording, not a token") —
  failure; documented in FX-WO-EDIT.md / FX-SYSTEM-UTILS.md.
- `EngineReportsCustomerSelectorTest.completePopulationMatchesSql
  GroundTruth:211`, `.newPopulationUsesCustomerSinceWindow:166`,
  `.notseenPopulationIncludesNeverServed:154` ("Customer population
  exceeds 10000 rows") — errors; the FX-WO-EDIT.md base run listed
  two of the three, the third reproduces identically on the clean
  control tree (ambient: the cumulative population in the shared run
  crosses the 10000-row cap before these classes execute).

Everything else green, including the full portable import suite and
this lane's `AutosImportTimeClockTest` (1/1).

## VERIFICATION LOG

- RED: `AutosImportTimeClockTest.timeClockAndWoPunchesImport` failed
  `expected: <7> but was: <0>` pre-implementation (import summary:
  both tables "retained only in source"); GREEN 1/1 post.
- Live `--import-mdb` CLI against the research MDB into scratch dirs
  (twice — clean re-runs): completes cleanly; `tblPRPayType: 11
  mapped`, `tblEmpTimeClock: 140 mapped, 11 retained`,
  `tblWOLaborEmpTime: 586 mapped, 88 retained`.
- Landed profile verified by direct H2 queries on the scratch store:
  kind/link/notes/closure counts as reported above;
  `started_at < '1900-01-01'` = 0 rows; external_record_links for
  the punch tables = 0 (by design).
- Retained-row reconciliation: jackcess census of both tables
  reproduces the importer's skip categories exactly (11/11 and
  88/88 — see CONFIRMED & FIXED).
- Full suite under `flock -w 7200 /tmp/errs-tests.lock ./mvnw test`:
  branch 872 run (2 failures + 3 errors, all external to this lane) vs
  clean-tree control at base `8399212`: 871 run, the identical
  failure set — see PRE-EXISTING TEST FAILURES.
