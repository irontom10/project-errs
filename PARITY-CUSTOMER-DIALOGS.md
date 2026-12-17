# PARITY-CUSTOMER-DIALOGS.md — round 8 Priority D: residual
# customer/reminder/labor dialogs

Scope: the six residual legacy form families of the full-parity
blueprint Priority D — frmCRCreateLabor/frmCRLaborSub,
frmCustomerAltSub/frmCustomerSearchHistory, frmQELaborTypeSearch,
frmABMMenuOpt/Sub, frmCOMPartsLabor, frmRecordUpdate/frmRecSub.
Each item is dispositioned individually as IMPLEMENTED (red-green
tests + real-browser verification), named EQUIVALENT with evidence,
or an evidence-backed HANDOFF / EXTERNAL-BLOCKED with a concrete
primary-evidence blocker and a migration/surface sketch. No item is
left "out of scope".

Ownership honored: `internal/customer/**`, `internal/labor/**`,
`internal/reminders/**`, `internal/estimate/**`, `internal/workorder/**`
(view/detail surfaces reached from the assigned forms), associated
templates/tests; `static/css/a2k.css` append-only (four rules for the
frmRecSub list). ZERO schema changes: migrations run 001–019 and
0020+ belongs exclusively to the system lane. Forbidden lanes
(system/reports/accounting/banking/print templates/engine money
semantics) untouched.

Sources read before editing: `~/.hermes/cache/errs-r8-next-wave.md`
(Priority D + disposition rules), `~/.hermes/cache/errs-r8-live-evidence.md`,
`CONVENTIONS.md`, kb/03-db-schema-raw.sql (tblCRLabor 201-209,
tblReminders 960-966, tblRemindersSet 968-978), kb/08 §4.3 (CR forms =
marketing recall semantics), kb/11-coverage-matrix.md:522-523
(switchboard → internal/system), kb/13-history-import.md:116 (import
exclusions incl. tblCustomersAlt, tblCRLabor), kb/15-parity-matrix.md
(127/131 CR partial, 20-21 ABM orphan, 122 COMPartsLabor, 350-351
RecordUpdate/RecSub "unresolvable"), corpus
`kb/corpus/Autos2000-mde-str16.txt` (per-item line cites below),
`vm/shots` (custresults.png, findcust1.png, laborsearch101.png).

Verification: red-green per item (every new test failed against base
code first), per-item targeted suites, the full locked suite under
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test` (pipefail, log to
file), and real-browser automation (Playwright/Chromium headless)
against a private dev instance on port 8097 (dev profile, loopback,
shop 363, dev DB `errs_db_2`), stopped before reporting. Browser
fixtures planted via SQL and self-cleaned in a shell trap; cleanup
proof below. **21/21 browser checks passed, zero console errors.**

## IMPLEMENTED (per-item, hashes + evidence)

### 1. frmQELaborTypeSearch — commit `9e04d34`

Legacy frmQELaborTypeSearch (corpus 19856-19990: txtLaborType
"Labor Type ID" / txtTitle "Labor Type Search By" + cmdSearch over
lstMatches) is the in-flow labor-type fragment search on the QE line
form; the ERRS QE line form previously exposed only the full catalog
select. `LaborService.codeSearch(q, limit)` adds the bounded
fragment query (code/title LIKE, empty = full catalog via
`allCodes()`); `/estimates/{id}?lq=` narrows the picker and the
template renders a "Labor search" box beside the parts box plus a
"(no labor type matches)" placeholder.

- Tests: `EstimateLaborSearchTest` (2 methods) red on base (picker
  ignored the fragment), green after.
- Browser: `parity-d-estimate-labor-search.png` — fragment match
  renders, non-match drops out, empty search keeps both codes.

### 2. frmCustomerSearchHistory — commit `9f81207`

Legacy frmCustomerSearchHistory ("Find Customer to View History",
corpus 14775) filters by Company Name / Last Name / PhoneNumber
fragments (corpus 82024, 83200, 84186: CompanyName Like,
ContactLastName Like, PhoneNumber Like). The ERRS customer list
general search covered company/name only; `CustomerService` now ORs
a shared `phoneSearchPredicate()` (EXISTS over
`customer_contacts.phone`, bound typed args) into `list()` and
`gridPage()`, and the list search box placeholder names the phone
field.

- Shared-SQL rule: `H2GridSqlCompatTest.customerPhoneSearchPredicateExecutesOnH2`
  proves the predicate on portable H2 MODE=MySQL.
- Tests: `CustomerPhoneSearchTest` (3 methods) red on base, green
  after; name-fragment path regression-guarded.
- Browser: `parity-d-customer-phone-search.png` — the planted
  customer is found by phone fragment and excluded by a
  non-matching fragment.
- Named equivalents for the history dialog itself: the new-WO
  "Customer Search" page (`workorder/new.html`) carries the legacy
  three-column result grid (Name | Company Name | Phone Number —
  restored in main `1fecabf` and re-confirmed by the round-8 VM run
  in `errs-r8-live-evidence.md`), and the WO detail toolbar exposes
  the Customer History button; the customer list is the
  maintenance surface.

### 3. frmRecSub — commit `1c1db0d`

frmRecSub opened from frmWODetail (`~sq_cfrmWODetail~sq_cfrmRecSub`,
objects tsv 1938) is the "Previous Recommendations" list (corpus
26521: SELECT WorkorderID, Recomandation FROM tblWorkorders WHERE
VehicleID = the WO's vehicle). `WorkOrderViewService
.previousRecommendations(woId)` mirrors that query on the existing
schema: same asset, other work orders carrying a recommendation
note, own WO excluded, newest first, cap 20. The WO detail renders
the list under the Recommendations box (a2k.css append:
`.wo-prevrecs`/`.wo-prevrec`).

- Tests: `WorkOrderPreviousRecsTest` (2 methods) red on base (model
  attribute absent), green after; symmetry from the prior side
  covered.
- Browser: `parity-d-wo-previous-recs.png` — section, prior WO
  number and note render on the detail.
- This supersedes kb/15:351 ("NO-COUNTERPART … unresolvable") with
  primary evidence.

### 4. frmCRCreateLabor + frmCRLaborSub — commit `26c42eb`

Legacy frmCRCreateLabor/frmCRLaborSel ("Custom Labor Reminders",
corpus 12398-12445) is labor-reminder CREATION: cboLaborID over the
labor types, Days/Miles (tblCRLabor), cboRun Yes/No, generating the
per-vehicle reminder set (tblRemindersSet). frmCRLaborSub shares the
same cboLaborID combo (`~sq_cfrmCRLaborSub~sq_cfrmCRLaborSub~…`
query family, corpus 1713-1723) — one ERRS surface covers both.

Implementation on the existing plan/reminder tables (no migration):
`/reminders/labor` (titlebar "Custom Labor Reminders") hosts the
rule — the labor code binds a `maintenance_plans` row by name
(`<code> <title>`, reused across runs with intervals/active
refreshed), Days/Miles map to `interval_days`/`interval_miles`, Run
maps to `active`; generation adds one `maintenance_reminder` per
linked vehicle with `next_due_on = today + Days` and
`next_due_mileage = last odometer + Miles` (last odometer =
MAX(odometer_out) over non-void, non-deleted work orders). The
`/reminders` toolbar gains the "Custom Labor Reminders" link.
Shared SQL (`planNameLookupSql`, `lastOdometerSql`) proven on H2
MODE=MySQL by `H2GridSqlCompatTest.laborReminderSqlExecutesOnH2`.

- Tests: `LaborReminderCreateTest` (2 methods) red on base (POST
  404'd), green after: due date/due mileage/plan binding, Run=No
  deactivation, plan reuse across runs, mileage-less generation.
- Browser: `parity-d-labor-reminder-form.png` /
  `parity-d-labor-reminder-grid.png` — toolbar link, caption,
  customer search, Choose band, real form Generate, redirect to the
  grid showing the plan-bound instance. Zero console errors.
- Blueprint demand met: a generated reminder is tested despite the
  0 legacy tblCRLabor rows (snap20), fixtures self-planted.
- Documented deltas (see HANDOFF): the `AtWith` eligibility flag and
  a labor-code FK on the plan have no existing columns; the
  frmCRLaborSel output options (Export File / Mailing Labels /
  Post Cards / Preview) are print templates owned by the print lane
  (forbidden here) — the reminders grid is the on-screen list
  equivalent.

## HANDOFF / EXTERNAL-BLOCKED (concrete primary-evidence blockers)

### frmCOMPartsLabor — HANDOFF (migration-blocked)

> CLOSED by wave G (migration 0023 + /labor/commissions) — see
> PARITY-MIGRATION-WAVE.md.

Employee commission parts/labor summary: cboEmpSum open-ticket
combo + txtEmpSumFrom/txtEmpSumTo filtering `tblWOLabor.LComp = -1
AND LCompDate Between` (corpus ~12130-12260, ~4117). Blocker:
`work_order_labor` (portable-v1.sql) has no `lcomp`/`lcomp_date`
columns (and `work_order_parts` no `pcomp`/`pcomp_date`); kb/13:116
records the LComp flags as not imported; kb/15:122 marks the family
NO-COUNTERPART for the same reason. Migrations 0020+ belong
exclusively to the system lane; zero schema changes this round.
Sketch for the system lane: `ALTER TABLE work_order_labor ADD lcomp
BOOLEAN NOT NULL DEFAULT FALSE, ADD lcomp_date DATETIME NULL;` and
the pcomp/pcomp_date pair on `work_order_parts`, backfill false/NULL,
then the commission summary surface (internal/labor or employees)
with LComp-date filter and fixture tests.

### frmCustomerAltSub — HANDOFF (import/migration decision)

> CLOSED by wave G (customer_alts + import mapping + customer-detail
> Alternate Contacts) — see PARITY-MIGRATION-WAVE.md.

The alternate-customer variant reads `tblCustomersAlt` (2 rows in
snap20). kb/13:116 explicitly excludes tblCustomersAlt from the
history import; there is no ERRS table hosting the variant. Blocker
is an import-scope + schema decision owned outside this lane.
Sketch: decide the mapping (customer kind/notes columns vs a
`customers_alt` table), land it with the system lane's migration
sequence, then surface the variant on the customer detail.

### frmABMMenuOpt / frmABMMenuOptSub — HANDOFF (system lane)

Corpus 4606-4646: frmABMMenuOpt is the "ABM Menu Options" datasheet
over `SELECT tblSMMenu.strMenuText, tblSMMenu.ysnDisplay FROM
tblSMMenu` (Menu Option + Yes/No combo); frmABMMenuOptSub adds
"Run App" / "Set Props". That is the legacy switchboard menu variant:
kb/11-coverage-matrix.md:522-523 assigns the switchboard surface to
`net.errs.internal.system` — FORBIDDEN for this lane — and kb/15:20-21
records the forms as orphans with no tblABM* table. tblSMMenu is not
imported (kb/13:116 exclusions; no ERRS counterpart). Named
equivalence: the ERRS menubar (NavRegistry-contributed) is the live
menu; a user-editable switchboard option editor has no ERRS data
home. A live-VM attempt is outside this lane's authorization (the VM
is coordinator-owned per `errs-r8-live-evidence.md`, and that file
carries no ABM capture); the corpus form definition plus the kb
ownership assignment are the available primary evidence.

### frmRecordUpdate — EXTERNAL-BLOCKED (Peachtree) + HANDOFF note

Corpus 27846-27854 resolves the form: caption "Updating Peachtree
Records", lblRecordLabel "Checking Current Data", txtRecord progress
line, cmdRunExport "Run Export" — the progress dialog of a Peachtree
export run. The blueprint's external-only block list names Peachtree
live transport as EXTERNAL-BLOCKED when no credentials or transport
exist; none exist in this environment. Named equivalence for the
export listing: `InterfaceExportsReport` (internal/reports/system —
the rptSentToPeach/rptSentToQB consolidated report, System category).
The export RUN and its progress dialog belong to the system
interchange lane (HANDOFF); this supersedes kb/15:350
("NO-COUNTERPART … behavior unresolvable") with primary evidence.

## Superseded kb/15 rows

- 127/131 (frmCRCreateLabor/frmCRLaborSub "partial, DIALOG-SCOPE"):
  creation implemented (`26c42eb`); AtWith/FK/output deltas
  documented above.
- 350/351 (frmRecordUpdate/frmRecSub "NO-COUNTERPART,
  unresolvable"): resolved by primary evidence — frmRecSub
  implemented (`1c1db0d`), frmRecordUpdate dispositioned
  EXTERNAL-BLOCKED with a named equivalent.
- 20/21 (frmABMMenuOpt/Sub): HANDOFF to the system lane with corpus
  evidence and named equivalence.
- 122 (frmCOMPartsLabor): HANDOFF with migration sketch.

## Browser verification

Scripts `/home/irontom10/.hermes/cache/scratch/opencode/errs-browser-
parity-d.{mjs,sh}` and `…-d2.{mjs,sh}` (Playwright/Chromium headless,
dev profile on 127.0.0.1:8097, shop 363). 21 checks across the four
implemented flows (customer phone search, QE labor search, WO
previous recommendations, labor-reminder generation): **ALL PASS,
zero console errors** (console + pageerror listeners on every page).
Screenshots `parity-d-customer-phone-search.png`,
`parity-d-estimate-labor-search.png`, `parity-d-wo-previous-recs.png`,
`parity-d-labor-reminder-form.png`,
`parity-d-labor-reminder-grid.png`; results JSON
`errs-browser-parity-d-results.json`, `errs-browser-parity-d2-results.json`
(same directory). The private dev instance was stopped after
verification (port 8097 verified closed; the 8090/8091/8096 listeners
on the box are pre-existing main/other-lane instances, untouched).
No live-VM probe was issued by this lane.

## Test totals and suite evidence

New test methods (11): EstimateLaborSearchTest 2, CustomerPhoneSearchTest
3, WorkOrderPreviousRecsTest 2, LaborReminderCreateTest 2,
H2GridSqlCompatTest +2 (customer phone predicate, labor-reminder
SQL). Red-green: every group ran red against base first (compile-level
or assertion-level failure signatures recorded in the red logs);
green after the fixes.

- Locked suite run 1 at `1c1db0d`: `/tmp/opencode/full-suite-parity-d-run1.log`
  — 578 tests, 1 failure: `EngineApTest.billAndPaymentHappyPath`
  (pre-existing; see below).
- Locked suite final at `26c42eb`: `/tmp/opencode/full-suite-parity-d.log`
  — 581 tests, 1 failure: `EngineApTest.billAndPaymentHappyPath`
  (pre-existing, same as run 1; every parity-D test green).

## Cleanup proof

Shell-trap cleanup after each browser run; post-sweep counts on
`errs_db_2`: customers `PBDN%`/`LRB%` 0, estimates `PBDNE%` 0,
work_orders `PBDNW%` 0, assets `PBDNV%`/`LRBVEH%` 0, labor_codes
`PBDN%`/`ZLR%`/`ZLB%` 0, maintenance_plans `ZLR%`/`ZLB%` 0,
fixture maintenance_reminders 0. Four orphan `ZLB%` labor codes from
an early wrapper run (export clobbered the cleanup variable) were
purged manually and the wrapper fixed; the final run's trap verified
clean. Java-test fixtures self-clean in `@AfterEach` (reminders →
plans → work orders → links → assets → customers → labor codes,
dependency order).

## PRE-EXISTING FAILURES

- `EngineApTest.billAndPaymentHappyPath`: fails in the locked suite
  AND alone on this tree; the lane diff touches no `engine/**` file
  (`git diff c6a40e8..HEAD --stat` confirms); the fix exists
  unmerged on `worker/parity-print` `4db6c8b`. Not chased per mission
  rules.
- `EngineJournalTest.concurrentPosters` (shared-DB flake): did not
  fail in either locked run.

## Commits (branch `worker/parity-customer-dialogs`, local only — never pushed)

Base `c6a40e8`:

1. `9e04d34` QE detail: in-flow labor-type fragment search (frmQELaborTypeSearch)
2. `9f81207` customer list: phone-fragment general search (frmCustomerSearchHistory)
3. `1c1db0d` WO detail: Previous Recommendations list (frmRecSub)
4. `26c42eb` Reminders: Custom Labor Reminders generation (frmCRCreateLabor)
5. report commit (this file, last)
