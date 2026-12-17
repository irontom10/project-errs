# PARITY-KB15.md — round-8 wave H: kb/15 out-of-scope sweep

Lane: research/disposition (no implementation). Branch `worker/parity-kb15-sweep`,
base main `3367594`. Date: 2026-12-17. This is the ONLY file this lane commits;
the corpus edits it reports (`kb/15-parity-matrix.md`, `kb/16-print-sweep.md` in
`~/git/autos2000`) are left UNCOMMITTED by instruction and listed below.

## Mission

Reclassify every historical `out-of-scope` row of `kb/15-parity-matrix.md`
against the merged-main ERRS tree, giving each a verdict:

- **IMPLEMENTED** — an ERRS surface exists; named route/commit + evidence.
- **EQUIVALENT** — a named ERRS/deployment/browser-native surface replaces the
  legacy form; evidence pointer.
- **EXTERNAL-BLOCKED** — primary evidence only (corpus line cites, kb/07 live
  notes, shop-MDB schema facts); no assumptions.
- **OPEN** — blocker named + implementation sketch. No row stays silently
  out-of-scope.

Rules honored: no migrations, no code changes (none were needed — every gap
found is dispositioned, not fixed); `internal/reports/**`, print infra and
build files untouched; private browser instance on **127.0.0.1:8102 only**
(dev profile, loopback); zero JS console errors; no assertions against
ambient shop-363 data (structure-only checks; one read-only WO detail page).

## Inventory correction (count discrepancy)

`kb/15`'s Summary table says **60** out-of-scope rows. The actual count of
unique `out-of-scope` rows in the Forms table is **62** (both the Forms table
and the mirrored "Delta versus kb/11" table carry the same 62). The ~128 grep
hits for "out-of-scope" include the mirrored table and evidence-text mentions;
`frmPartGroupsBCDSub` (verified) and `frmWOSafeSub` (partial) are NOT
out-of-scope status rows. Arithmetic confirms 62: the kb/15 header states a
429-form spine, and 299 verified + 52 partial + 16 unverified + 0
unverified-stale + **62** = 429 (with 60 the total would be 427). The Summary
table is corrected in the in-place kb/15 edit.

## Verdict table (62 rows)

Evidence shorthand — **BANK** = PARITY-BANKING.md (banking lane, commits
a788d08/ccc19f7/184c0bd/7673953); **SYS** = PARITY-SYSTEM.md (system lane,
commits 3477ba8, 91adf65+01655b7, 870c1f8+b2392e2, 416825a, 55842fb,
5397d0a); **CD** = PARITY-CUSTOMER-DIALOGS.md; **shot** = browser screenshot
under `~/.hermes/cache/scratch/opencode/kb15-sweep/` (probe
`errs-browser-kb15-sweep.mjs`, 2026-12-17, port 8102, results
`kb15-sweep-results.json`); corpus cites = `kb/corpus/Autos2000-mde-str16.txt`.

| # | Legacy form | Verdict | Named equivalence / blocker | Evidence |
|---|---|---|---|---|
| 1 | Form1 | EQUIVALENT | legacy startup/shell form; ERRS home + menubar replace it | shot kb15-home-menubar.png; read-path.js `/` |
| 2 | frmArchiveData | EQUIVALENT | Data Utilities backup download (.sql snapshot) + Database Restore tab = archive round-trip; selective/periodic retention is infrastructure (server-side DB) | SYS 55842fb/5397d0a; shots kb15-data-utilities-utilities.png, kb15-data-utilities-restore.png |
| 3 | frmAttachmentManagerOneFile | IMPLEMENTED | `/system/attachments` record-scoped upload/list/download/delete, allowlists, sha256 | 91adf65 + fix 01655b7; SYS:108-120; AttachmentTest (7), AttachmentPageTest (2); probe sha256 byte-exact round trip |
| 4 | frmBackUp | IMPLEMENTED | owner-only backup download on Data Utilities; shared server DB refuses fail-closed | 55842fb; SYS:184-191; DataUtilityControllerTest; shot kb15-data-utilities-utilities.png (`#backup-download`) |
| 5 | frmBackupPopup | IMPLEMENTED | same backup-download surface as frmBackUp | 55842fb; SYS:184 |
| 6 | frmBankAccounts | IMPLEMENTED | bank accounts CRUD + search + type maintenance + print | BANK:118 (probe: created/edit/print checks) |
| 7 | frmBankPrintDialog | IMPLEMENTED | print with dialog titles; multi-select checkbox binding | BANK:118 + 184c0bd (BankingPageTest#multiSelectCheckboxFormsBindEveryValue) |
| 8 | frmBankSearchDialog | IMPLEMENTED | search by account number / bank name / type | BANK:118 |
| 9 | frmCalculator | EQUIVALENT | native browser/OS calculator; WO detail System dropdown renders Calculator marked off ("desktop calculator not applicable in ERRS") | corpus 56965 `acCalculator`; shot kb15-wo-detail-interfaces.png |
| 10 | frmCalendar | EQUIVALENT | native browser/OS calendar; ERRS uses native `type=date` inputs throughout (qb-export begin/end, daily-closing between/and) | shots kb15-qb-export.png, kb15-daily-closing.png |
| 11 | frmCalendarNew | EQUIVALENT | same as frmCalendar | same |
| 12 | frmCashBegin | IMPLEMENTED | beginning-balance prompt ("Please enter the beginning balance of the Cash Drawer.") | BANK:123 (probe: opening balance) |
| 13 | frmCashDate | IMPLEMENTED | cash drawer date-range views | BANK:123 (probe: range) |
| 14 | frmCashDrawEdit | IMPLEMENTED | per-day Opening Date/Amount maintenance = cash_drawer_days | BANK:124; corpus 10948-11002 |
| 15 | frmCashDrawEditSub | IMPLEMENTED | drawer-day datasheet subform | BANK:124 |
| 16 | frmCashDrawToday | IMPLEMENTED | today view | BANK:123 |
| 17 | frmCDSub | OPEN | blocker: name-only corpus evidence (object list 80583-80595; `$Form` 74411) — no field-level decode anywhere; module UNUSED in shop data (tblCashDraw 0 rows, kb/08 §8.1 [V]). Sketch: live-VM pass (coordinator-owned) or deeper corpus decode; no surface invented | BANK:125 UNRESOLVED-LIVE-QUESTION |
| 18 | frmCDSubLimit | OPEN | same as frmCDSub | BANK:125 |
| 19 | frmCheckPrintDialog | IMPLEMENTED | print current / range / marked checks | BANK:119 + 184c0bd |
| 20 | frmCheckReconciliation | IMPLEMENTED | control expressions verbatim; probe checkbook 6.50, Balance Difference −93.50, Unresolved −100.00 | BANK:122; corpus 11311-11380 |
| 21 | frmCheckRecRegister | IMPLEMENTED | reconciliation uncleared views | BANK:122 |
| 22 | frmCheckRegister | IMPLEMENTED | check register (zCheck Register family) | BANK:119 |
| 23 | frmCheckSearchDialog | IMPLEMENTED | payee search | BANK:119 |
| 24 | frmCheckWriter | IMPLEMENTED | write with auto numbering, payee datalist, cleared/void | BANK:119 (probe: write + 501) |
| 25 | frmClean | EQUIVALENT | legacy "Clean Temp Data" (corpus 17527 `lblClean`; kb/07-vm-lab.md:1085-1088 Data Utilities submenu; kb/11:481) cleans tblTemp* working sets; the ERRS schema has NO temp working sets (db/ scan: only inspection_templates matches "temp") — nothing to clean. Named server-maintenance equivalent: owner-gated Data Utilities (wipe/restore/backup) + `/system/info` Database Information inspection | shots kb15-data-utilities-wipe.png, kb15-system-info.png |
| 26 | frmCompanyPolicy | IMPLEMENTED | `/system/settings` policy tabs (estimate/invoice/warranty/counter/more) + "Company Policy & Disclaimers" hub link for discoverability | 55842fb; SYS:162-171; shots kb15-settings-policy.png, kb15-system-hub.png |
| 27 | frmCWStubDetail | IMPLEMENTED | stub lines persist per transaction (check_stub_lines) | BANK:120; corpus 15026-15040; probe "stub line persists" |
| 28 | frmDemo | EQUIVALENT | demo shell; no user surface; ERRS startup is a real session (no demo mode needed) | shot kb15-home-menubar.png |
| 29 | frmDeposit | IMPLEMENTED | multi-receipt picker, per-method totals, print; GL equivalence documented | BANK:121 + 184c0bd |
| 30 | frmExpireMessage | EQUIVALENT | legacy Amcom trial-expiry prompt (corpus 75506); ERRS has no license/trial lifecycle — deployment is operator-managed | DEPLOYMENT.md (profiles/sections); no counterpart surface required |
| 31 | frmHidden | EQUIVALENT | hidden shell form; no user surface | shot kb15-home-menubar.png |
| 32 | frmImport | IMPLEMENTED | Data Utilities import tab: owner-only `.mdb` import + **Wipe & Import** (backup first) = legacy "Import After Setup" (corpus 17502-17516: "DELETE ALL the data in your system and then restore your old data from the backup copy"). Delta: legacy Access `.bak` copies need conversion; ERRS accepts `.mdb` imports and `.sql` snapshots | DataUtilityController import/wipe-import; shot kb15-data-utilities-import.png; supersedes SYS:217-225 OUT-OF-SCOPE note (blueprint: do not point only at the offline Python importer) |
| 33 | frmImportArchive | IMPLEMENTED | import tab (`.mdb`) + Database Restore tab (`.sql` replay, seed identity kept, backup-first, one transaction) | 5397d0a; SYS:193-215; shot kb15-data-utilities-restore.png |
| 34 | frmImportFromQB | OPEN | **Precise format-incompatibility report** (blueprint rule): ERRS's QB surface is EXPORT-ONLY — `QbIif.java` is a write-only `.iif` writer and no IIF reader exists anywhere in `src/main` (grep-verified; `InterchangeExportService` only writes). The legacy form is name-only in the corpus (373/35407/58755/74655/78912/80664 — form-name listings; the MDE is compiled with no control definitions), so the exact legacy field mapping is unresolvable without a live-VM pass. NOT external-blocked: QuickBooks IIF is local (blueprint external-only rule). Blocker: no reader exists and IIF-import implementation is outside this disposition lane's small-fix allowance. Sketch: add a `QbIif.read` parser (`!TRNS`/`!SPL`/`!ENDTRNS`), an owner-gated Data Utilities import variant, journal-engine mapping with balance validation + audit rows; resolve the legacy field map first via a coordinator-owned live-VM pass | QbIif.java; InterchangeExportService.java:185 |
| 35 | frmMessage | EQUIVALENT | message shell; ERRS uses status/alert messaging (role=status / role=alert, e.g. data-utilities.html:20-21) | shot kb15-data-utilities-utilities.png |
| 36 | frmMitchellInterface | EXTERNAL-BLOCKED | third-party Mitchell estimator interface (corpus ~21230-21431: `cboMitchell`, `MitchellDrive`, "Mitchell CD Driver Letter"; WO Interfaces menu family). No Mitchell credentials, transport or file-format spec exists in this environment. No named local equivalent: the WO detail Interfaces dropdown renders "(no captured function list — kb/13)" | corpus cites; shot kb15-wo-detail-interfaces.png |
| 37 | frmMMList | EQUIVALENT | legacy data-file location editor over tblTempLocations = server-side DB configuration in ERRS: profile datasource URL / `ERRS_DB_URL`, one shop per instance (`errs.shop-id`) | DEPLOYMENT.md §3; shot kb15-system-info.png |
| 38 | frmMMListSub | EQUIVALENT | datasheet subform of the same location editor; same deployment surface | same |
| 39 | frmMultEditLocations | EQUIVALENT | same deployment/settings surface as frmMMList | same |
| 40 | frmMultLocations | EQUIVALENT | same deployment/settings surface as frmMMList | same |
| 41 | frmNetWorkSetup | EQUIVALENT | LAN multi-user desktop configuration → ERRS is a server app served over HTTP; deployment is systemd + profile configuration; no in-app LAN setup surface exists or is needed | DEPLOYMENT.md; shot kb15-system-info.png |
| 42 | frmOpenCompany | EQUIVALENT | company-file open shell → a server app serves exactly one shop per instance (`errs.shop-id`); no company-file concept | DEPLOYMENT.md §3 |
| 43 | frmPAWDisconnect | EXTERNAL-BLOCKED | Peachtree/PAW live transport cannot be reproduced: kb/07-vm-lab.md:186 records PAWDATA.MDB as a DIFFERENT product's data (Sage/Peachtree-style company files, not Autos2000 login); corpus search 79428 found no Autos2000-side PAWData writer; no credentials/transport exist. Named local equivalent for the export half: `/system/peach-export` local TSV (3477ba8) | SYS:93-106; kb/07:186 |
| 44 | frmPAWExport | IMPLEMENTED | `/system/peach-export`: local tab-delimited Peachtree company-file export under the shop's exports dir + download; sent marks reuse `export_marks` (`system_code='peach'`). Delta: the PAWData.mdb live transport stays EXTERNAL-BLOCKED (row 43) | 3477ba8; SYS:93-106; shot kb15-peach-export.png |
| 45 | frmPeachExport | IMPLEMENTED | same Peachtree export surface as frmPAWExport | 3477ba8; SYS:93; shot kb15-peach-export.png |
| 46 | frmPrevRec | IMPLEMENTED | `RecordNavService` + `recnav` fragment render previous/next links on WO, customer, vehicle and estimate detail pages | 55842fb; SYS:173-182; dedicated probe (WO 25520 prev/next) |
| 47 | frmPRTypeQuickList | IMPLEMENTED | full pay-type maintenance (OT fields, W2 box, exp-acct validation) + quick list | BANK:127 (probe: save/list/quick-list) |
| 48 | frmQBExport | IMPLEMENTED | `/system/qb-export`: QuickBooks Integ `.iif` download, date range + Include Previously Sent + Unpaid AR, one GENERAL JOURNAL txn per WO with balanced TRNS/SPL, sent marks (`export_marks`) + audit; byte-validated (282 TRNS lines == 282 exported WOs) | 3477ba8; SYS:68-82; shot kb15-qb-export.png (chkIncPrev/chkUnAr/begin/end) |
| 49 | frmQBUnckeck | IMPLEMENTED | `/system/qb-uncheck`: audited undo (`export_marks.undone_at/_by`) + per-system sent listing | 3477ba8; SYS:84-91; shot kb15-qb-uncheck.png |
| 50 | frmRevBkp | IMPLEMENTED | Database Restore tab: owner-only, checkbox + exact `WIPE` token, `.sql` snapshot upload, backup-first, one-transaction replay, seed identity kept; shared DB refuses 409 before any side effect | 5397d0a; SYS:193-215; shot kb15-data-utilities-restore.png |
| 51 | frmRTOption | EXTERNAL-BLOCKED | Real Time Labor Guide options dialog; third-party guide family; no local tblRT* table in the shop MDB (kb/15:355); WO Interfaces "Import from RealTime" (corpus 56971 `acRealTime`). No RT Guide credentials or transport exist in this environment | corpus 56971; shot kb15-wo-detail-interfaces.png |
| 52 | frmRTSavedEstimates | EXTERNAL-BLOCKED | Previously Saved RT Guide estimates (corpus 28696 `lstCanned` over `qryRTSavedEstimates`); third-party product data, no local table. Named local equivalent for saved-estimate reuse: ERRS canned-jobs surface (Add/Find/List Canned Job — kb/16:84-85 menu_wo5 capture) | corpus 28696 |
| 53 | frmScreenSorts | IMPLEMENTED | `/system/screen-sorts` + `ScreenSortService` grid registry; users grid integrated end-to-end (aria-sort + stored preference). Scope note: `ListGrid.sort` has 66 call sites across 20 modules; the registry documents the adoption path | 416825a; SYS:149-160; shot kb15-screen-sorts.png |
| 54 | frmSpell | EQUIVALENT | native browser spellcheck replaces the legacy tblSpell word-list accessory; ERRS editable fields (textarea/text inputs) render on WO detail and settings pages — verified present in the browser check | shot kb15-wo-detail-interfaces.png (editable-field count > 0) |
| 55 | frmSplashScreen | EQUIVALENT | browser load replaces the splash screen | shot kb15-home-menubar.png |
| 56 | frmStartUp | EQUIVALENT | normal browser startup + auth replaces the startup shell | shots kb15-home-menubar.png, kb15-authenticated.png |
| 57 | frmStartWONumber | IMPLEMENTED | `/system/starting-numbers`: concurrency-safe floor per kind (`max(start_value, MAX(data)+1)`, `FOR UPDATE` lock, unique-key guard); imported identifiers never renumbered — supersedes the kb/15 "no server-app meaning" disposition | 416825a; SYS:136-147; shot kb15-starting-numbers.png |
| 58 | frmUpdateBCDParts | EXTERNAL-BLOCKED | external BCD parts price-feed updater; third-party feed; no feed credentials or transport exist in this environment. Named local equivalents: parts price maintenance and group BCD prices (frmPartGroupsBCDSub — partsearch-e2e.js 14/14, kb/15:284) | kb/15:284 |
| 59 | frmUpdateData | IMPLEMENTED | Database Restore tab (same surface as frmRevBkp) | 5397d0a; SYS:193 |
| 60 | frmWorldPac | EXTERNAL-BLOCKED | modWorldPac third-party interface (corpus 34730-34738: "AUTOS2000 WorldPac Interface", "Starting the AUTOS2000 WorldPac Interface..........."; WO Interfaces "Import from WorldPac" — corpus 56973 `acWorldPac`). No local table in the shop MDB; no WorldPac credentials or transport exist | corpus cites; shot kb15-wo-detail-interfaces.png |
| 61 | Switchboard | EQUIVALENT | legacy main-menu shell → ERRS menubar (NavRegistry) + home | shot kb15-home-menubar.png |
| 62 | SwitchboardAmcom | EQUIVALENT | legacy shell variant; replaced by the same menubar/home surface | shot kb15-home-menubar.png |

Totals: **IMPLEMENTED 32 · EQUIVALENT 21 · EXTERNAL-BLOCKED 6 · OPEN 3** (= 62).

## frmABMMenuOpt / frmABMMenuOptSub (kb/15 partial rows — assigned)

Verdict: **EQUIVALENT** via the ERRS menubar. Primary evidence: corpus
4606-4646 — frmABMMenuOpt is the "ABM Menu Options" datasheet over
`SELECT tblSMMenu.strMenuText, tblSMMenu.ysnDisplay FROM tblSMMenu` (Menu
Option + Yes/No combo); frmABMMenuOptSub adds "Run App" / "Set Props". That is
the legacy switchboard menu-visibility variant. `tblSMMenu` is not imported
(kb/13:116 exclusions; no ERRS counterpart) and no tblABM* table exists, so a
user-editable switchboard option editor has no ERRS data home; the live menu in
ERRS is the NavRegistry-contributed menubar (browser shot
kb15-home-menubar.png; CD HANDOFF, PARITY-CUSTOMER-DIALOGS.md:176-191).
Caveat recorded: the blueprint (errs-r8-next-wave.md:39) asks for a live-VM
inspection before an unresolvable note; the VM is coordinator-owned and was
NOT driven by this lane, so the equivalence rests on the corpus form
definition + kb ownership assignment, per the user-assigned disposition.

## kb/16 reconciliation (pending items)

Browser confirmation ran 2026-12-17 against the merged tree on port 8102
(47/47 PASS, zero JS console errors):

- Reports/Marketing dropdown items 2-6 (Vehicle / Inventory / Repair Order /
  Daily Closing / Profit Producer selectors): the ERRS surfaces render in the
  merged tree — `/reports/Vehicle`, `/reports/Parts-Inventory`, `/reports/WO`,
  `/reports/daily-closing`, `/reports/Marketing` all 200 with family links;
  the Daily Closing dialog renders the legacy `[Daily Closing Totals]`
  controls (Between/And `from`/`to` + mode1 wo/counter/both + mode2
  closed/reopened/both radios). Shots: kb15-reports-*.png,
  kb15-daily-closing.png.
- Customer criteria "New Customers Between / Customer Source of / Customer
  Type Of": ERRS side implemented — `new-cust` family (NewCustReport,
  rptNewCust, from/to + q) and the `cust-source`/`cust-type` selector criteria
  (ReportCriteria.java:86, CustomerSourceReport.java:46); the Customers
  category page renders report links and the first view renders criteria
  controls (shot kb15-selector-Customers.png).
- Selector report views (Customers / Vehicle / WO categories): first family of
  each category opens with criteria controls rendered (shots
  kb15-selector-{Customers,Vehicle,WO}.png).
- REMAINING BLOCKED (unchanged): legacy-side pixel-parity captures for these
  selectors need the legacy VM (autos-lab), which is coordinator-owned and
  was not driven; the kb/16 VM-instability log (spontaneous guest shutdowns,
  focus chaos) remains the proof. Legacy capture status stays BLOCKED; ERRS
  rendered-selector existence is now verified.

## Browser verification summary

- Instance: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
  -Dspring-boot.run.arguments="--server.port=8102"` from this worktree;
  loopback-only (dev profile `server.address=127.0.0.1`); 8102 verified free
  via `ss -ltn` before launch; 8090/8091/8085 (other lanes) untouched.
- Probe: `~/.hermes/cache/scratch/opencode/errs-browser-kb15-sweep.mjs`
  (Playwright/Chromium headless, 1280x900), wrapper
  `errs-browser-kb15-sweep.sh`. **47/47 PASS**, zero JS console errors
  (favicon noise excluded; none observed).
- Read-only: every check is a GET render/structure assertion. No imports,
  wipes, restores or exports were run; no ambient shop-363 data values were
  asserted (one existing WO detail page inspected structurally).
- Fixture: one temporary owner account `KB15-OWNER` (user_id 1393,
  `is_owner=TRUE`, no permission rows) planted for the owner-gated Data
  Utilities checks, then deleted together with its audit rows. Residue proof:
  `shop_users`, `shop_user_permissions` and `errs_audit_events` counts for the
  fixture all 0 after cleanup.
- Artifacts: 25 screenshots + `kb15-sweep-results.json` under
  `~/.hermes/cache/scratch/opencode/kb15-sweep/`.

## Corpus edits (UNCOMMITTED, listed per instruction)

`~/git/autos2000` (separate repo; left dirty on purpose):

- `kb/15-parity-matrix.md`:
  - Summary table: `out-of-scope | 60` replaced by the four verdict counts
    (IMPLEMENTED 32 / EQUIVALENT 23 incl. frmABMMenuOpt+Sub / EXTERNAL-BLOCKED
    6 / OPEN 3), `partial | 52` → 50, plus a reclassification note (the
    historical count was 62, not 60; 429-form spine arithmetic).
  - 62 Forms-table rows: status `out-of-scope` → verdict + pointer to this
    report.
  - frmABMMenuOpt / frmABMMenuOptSub rows: `partial` → `EQUIVALENT` with the
    menubar equivalence evidence.
  - "Delta versus kb/11" mirror table: 62 rows `out-of-scope | SCOPE` →
    `<verdict> | KB15-SWEEP`; the two ABM rows → `EQUIVALENT | KB15-SWEEP`;
    reason-code legend extended with KB15-SWEEP.
  - Note: kb/15 is generated by `tools/gen-kb15.py`; regenerating would drop
    these in-place reclassifications (corpus edits stay uncommitted).
- `kb/16-print-sweep.md`: pending-selector markers reconciled (ERRS side
  verified 2026-12-17; legacy capture remains BLOCKED — VM coordinator-owned)
  + a round-8 wave H reconciliation section pointing at this report.

The autos2000 working tree also carried PRE-EXISTING modifications this lane
did not touch (`kb/13-history-import.md`, `tools/import_history.state.json`,
untracked `dumptypes.c/h`, `types.h`); they are listed here only so they are
not misattributed to the sweep.

## Code changes

None. No trivial reconciliation gap required a code fix, so no red-green
cycle and no locked-suite run were needed (the suite gate applies only when
code changes). The working tree contains exactly one new file: this report.

## Cleanup proof

- The private 8102 dev instance was stopped after the probe run; `ss -ltn`
  shows no listener on 8102 (verified 2026-12-17, post-probe:
  PORT-8102-CLOSED; the `mvnw spring-boot:run` wrapper exited with it).
- Fixture account and its audit rows removed; zero residue proven (above).
- No pushes. Local commit only, on `worker/parity-kb15-sweep`.
