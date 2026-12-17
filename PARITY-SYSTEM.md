# PARITY-SYSTEM.md — round 8 parity lane: system / interchange report

Scope: the assigned Autos2000 system/interchange feature-parity gaps on
`worker/parity-system-interchange` (base 8e756dd, 12 commits
b86caf7..19d3fae, never pushed): the QB/Peachtree interchange family
(export + audited undo + sent listing), the attachment manager, the
security-group manager, the starting-number / screen-sort /
company-policy preferences, per-record previous/next navigation, and
the backup/restore equivalence family — all on the new migration-0020
schema plus the migration-0021 audit-action widen. Domain ownership
honored: changes confined to `internal/system/**`,
`internal/attachments/**`, security/config, `internal/reports/system/**`
(untouched), `net.errs.portable` DataUtility/Import surface, their
templates/tests, and two new `db/*-migration-00NN.sql`. No edits to
other modules, print infrastructure, shared chrome, or build files.
a2k page skeleton, engine-only money, a2k.css classes only.

The kb/15 matrix dispositioned every form below out-of-scope or
partial in earlier rounds ("no external accounting interface", "no
attachment storage", "server-side restore is infrastructure", …).
Round 8 assigned them for implementation; each outcome below supersedes
the old delta with the migration-0020 schema and live evidence.

Verification: 92 new tests across 16 new test files (13+3 interchange,
7+2 attachments, 8+2 groups, 5+2 starting numbers, 6+3 screen sorts,
4+2 record nav, 7+3 restore, 13 data-utility controller, 12 migration
runner), each increment red-green before its commit; the full locked
suite `flock -w 7200 /tmp/errs-tests.lock ./mvnw test` is **610/610
green** (BUILD SUCCESS, no failure-hiding pipes), re-run after the
final template fix and re-verified at the final code state (19d3fae):
610 tests, 0 failures, 0 errors, exit 0 —
`/tmp/opencode/full-suite-r8sys-final.log`. Real-browser probes (headless Chromium 159 driven
over CDP) against the private dev instance on port 8096 (loopback-only):
**24/24 PASS** plus a dedicated record-navigation probe (prev/next
links render and follow on WO detail pages). Zero JS console errors:
the only console entries were the deliberate 409 from the
shared-database restore-refusal probe and one benign favicon 404 (the
app serves no `favicon.ico` — a pre-existing app-wide delta seen in
every lane's logs, not a lane regression).
Programmatic byte validation: the QB `.iif` download was sha-fetched
and parsed in-page (233,006 bytes, 282 `TRNS` lines == 282 exported
WOs, `!TRNS`/`!ENDTRNS` envelopes present); the attachment round trip
was sha256-compared byte-for-byte (upload → download → delete, 48/48
bytes, identical digest). Probe script
`~/.hermes/cache/scratch/r8sys-browser.mjs`; results below. A second,
independent probe (`/tmp/opencode/probe-parity-system.js`, results +
screenshots in `~/.hermes/cache/scratch/opencode/parity-system-shots/`)
drove the same surface end-to-end and finished **37/37 PASS**: settings
interfaces-tab field render + save, company-policy tabs, group
create/member-add (302 + row verified)/permission-grant (checkbox
persists), the full clerk authz matrix (owner-only pages 403;
`/customers` 200 while the group grant exists, 403 again after member
removal — inheritance revoke; page and API agree), group member-remove
+ group-delete (POST 302 + block gone), QB export with programmatic IIF
validation (header rows, CRLF, 941 TRNS / 4,705 SPL lines, every
transaction balanced, WO 17948 docnum present), undo, peach TSV
(943 lines), attachment upload → byte-exact download (69 bytes,
sha256-compared) → delete (row gone), starting-number save (500),
screen-sort save, backup 409 refusal, restore tab render, record nav
(prev+next), and **zero console errors** under URL-attributed capture
(the only benign entry was Chromium's implicit `/favicon.ico` request,
a pre-existing app-wide delta). Together the probes caught the two
template bugs fixed in 19d3fae (hardcoded peach-page `<head>` title;
literal-rendering export-file link).

## FORM STATUS

### frmQBExport — QB interchange export — IMPLEMENTED (3477ba8)

GET/POST `/system/qb-export` + `.iif` download. The file is a
QuickBooks Integ (`.iif`): `!TRNS`/`!SPL`/`!ENDTRNS` header rows
define the field maps per the kb/07 field map, then ONE GENERAL
JOURNAL transaction per exported WO (TRNS amount = +WO total, SPL
lines carry the parts/labor/tax detail; COGS + inventory cancel inside
the parts line). Date-range + `chkIncPrev` (include previously sent) +
`chkUnAr` (include unpaid-AR) options mirror the legacy dialog. The
only database write is the sent mark (`export_marks`, migration 0020,
unique per shop/WO/system) plus audit rows — the export never mutates
business data. Evidence: InterchangeExportTest (13),
QuickBooksExportPageTest (3), browser probe (`qb export run`,
`qb iif bytes`: sha f9d81ae7…, 282/282 TRNS lines; the Export Files
download link verified by a real click-driven download, 19d3fae).

### frmQBUnckeck — QB export undo — IMPLEMENTED (3477ba8)

GET/POST `/system/qb-uncheck` + the per-system "Data Sent" listing.
Undo is audited (`export_marks.undone_at`/`undone_by` stamped, audit
row written); the sent listing shows marked vs. unmarked WOs per
system so the owner can re-send precisely. Evidence: InterchangeExportTest
(undo symmetry cases), browser probe (`qb undo run`: 282 unchecked ==
282 exported).

### frmPeachExport / frmPAWExport — Peachtree export — IMPLEMENTED (local file, 3477ba8); PAWData.mdb transport BLOCKED

GET `/system/peach-export` writes a local tab-delimited Peachtree
company-file export (the legacy frmPeachExport payload) under the
shop's exports directory and offers it for download; sent marks reuse
`export_marks` with `system_code='peach'`. **Blocker (evidence-based):**
the legacy PAWData.mdb live transport cannot be reproduced — kb/07-
vm-lab.md:186 records that "PAWDATA.MDB in the app tree is a DIFFERENT
product's data (Sage/Peachtree-style company files), not Autos2000
login", and the corpus search (79428) found no Autos2000-side PAWData
writer; the legacy form wrote into another vendor's file format with
no ERRS-side specification. The local-file export is the honest
parity surface. Evidence: InterchangeExportTest (peach cases), browser
probe (`page /system/peach-export` renders "Export to Peachtree").

### frmAttachmentManagerOneFile — attachment manager — IMPLEMENTED (91adf65, fix 01655b7)

GET/POST `/system/attachments` + `attachments.html`, wired from the
system hub and Data Utilities. Record-scoped entity allowlist (WO,
estimate, customer, asset, …); extension + declared-content-type
allowlist (pdf/png/jpg/jpeg/gif/txt/csv/doc/docx/xls/xlsx); 10 MB cap;
server-generated UUID storage names under
`<data-dir>/attachments/<shopId>/`; sha256 recorded per row. The
01655b7 fix proves entity existence BEFORE any bytes hit disk (the
legacy shell stored orphans). Upload → list → download → delete all
live. Evidence: AttachmentTest (7), AttachmentPageTest (2), browser
probe (`attachment upload` id=72, `attachment bytes` sha256
df0a55c7… equal both sides, `attachment delete`).

### frmAddGroups / frmSecSettings (+Sub) — security groups — IMPLEMENTED (870c1f8; delete-transaction fix b2392e2)

GET/POST `/system/groups` + `groups.html` on the migration-0020
`user_groups` / `user_group_members` / `user_group_permissions`
tables (legacy had no group table — kb/15 row 23; round 8 introduced
the schema). `UserPermissions.allowedModules` is now direct-UNION
group grants with the owner override and deny-by-default preserved;
`directModules()` exposes the un-grouped grants. `PermissionInterceptor`
gates `/system/groups` and `/system/users` owner-only. Group create /
rename / member add / remove / per-module permission save / delete
(all one transaction, b2392e2) are live. Evidence: GroupsTest (8),
GroupPageTest (2), browser probe (`group create` id=100, `group member
+ permissions`, `group delete`).

### frmStartWONumber — concurrency-safe starting numbers — IMPLEMENTED (416825a)

`starting_numbers` (shop_id, kind) with kinds workorders/estimates/
customers/vehicles (legacy tblStartingNumbers counterparts with an
ERRS equivalent). `/system/starting-numbers` lets the owner set a
floor per kind. The effective next number is
`max(start_value, MAX(data)+1)` and derivation locks the row `FOR
UPDATE`, so concurrent WO creation serializes on the lock; the
`uq_work_order_number` unique key is the final guard. Imported
identifiers are never renumbered (the floor never drops below existing
data). Evidence: StartingNumbersTest (5), StartingNumbersPageTest (2),
browser probe (`starting number set` value=25000).

### frmScreenSorts — per-user grid sort preferences — IMPLEMENTED (416825a)

`screen_sorts` (shop, user, grid) + `/system/screen-sorts` page.
`ScreenSortService` holds a registry of sortable grids; the `users`
grid is integrated end-to-end (`ListGrid.sort` renders
`aria-sort` and the controller applies the stored preference). Honest
scope note: `ListGrid.sort` has 66 call sites across 20 modules —
full adoption is outside this lane; the registry documents the
adoption path (register a `GridSpec`, read the preference in the
controller). Evidence: ScreenSortTest (6), ScreenSortPageTest (3),
browser probe (`screen sort drives grid`: users grid opens sorted
descending, then reset).

### frmCompanyPolicy — company policy & disclaimers — IMPLEMENTED via existing surface (55842fb)

kb/15 row 121 recorded the legacy policy memos as empty in the shop
snapshot and shop identity as living in `/system/settings`. The
policy/disclaimer content is already implemented by the `/system/
settings` policy tabs (estimate/invoice/warranty/counter/more —
`ShopPreferences`, covered by EngineCompanyPreferencesTest); this lane
adds the missing discoverability: a "Company Policy & Disclaimers"
hub link on the system page. Evidence: browser probe
(`page /system/settings?tab=estimate`).

### frmPrevRec — record-to-record navigation — IMPLEMENTED (55842fb)

`RecordNavService` resolves PK-order neighbours (shop-scoped for
work_orders/estimates, global for customers/assets, deleted assets
excluded) and the `recnav` fragment renders previous/next links on the
WO, customer, vehicle and estimate detail pages — exactly the pages
that lacked them. Evidence: RecordNavTest (4), RecordNavPageTest (2),
dedicated browser probe (WO 25520 detail renders both Previous and
Next record links; following Previous navigates to WO 25519 whose own
recnav links are intact).

### frmBackUp / frmBackupPopup — database backup download — IMPLEMENTED (55842fb)

Owner-only backup download on Data Utilities: the portable single-shop
H2 database is snapshotted through the same fail-closed code path that
guards the wipe and handed to the owner. A shared server database
REFUSES before producing anything (a multi-tenant dump would export
other shops' data). Evidence: DataUtilityControllerTest (backup
refusal + owner gating cases).

### frmRevBkp / frmUpdateData — restore from backup — IMPLEMENTED (5397d0a)

POST `/system/data-utilities/restore` + the "Database Restore" tab:
owner-only, checkbox + exact `WIPE` token, `.sql` snapshot upload —
same gating as the wipe. H2-only (portable single-shop); the shared
server database refuses with 409 BEFORE any backup or delete. Data-only
replay: the deployed schema (migration-owned) and the SEED_TABLES
identity set (shop, users, permissions, audit, migration ledger, zip
codes, preferences, disposable marker) are kept, so a restore never
regresses accounts or the migration ledger; snapshot INSERTs for
non-seed tables replay in ONE transaction after the business tables
are cleared. A fresh backup is taken BEFORE the first DELETE; any
failure rolls the whole replay back. Probe-verified fix: the
FK-integrity toggle-back moved out of the transaction's `finally` —
H2 implicitly commits pending work on `SET` commands, so a `finally`
toggle committed a FAILED transaction's deletes (the wipe path had the
same latent bug); the new `inTxFkOff` helper toggles back on the
success path only, repairing the setting from a fresh connection on
failure. Evidence: RestoreTest (7 — replay+audit, seed identity kept,
owner/token gating, non-snapshot rejection, rollback on bad snapshot,
fail-closed without backup, splitter), DataUtilitiesRestorePageTest
(3 — render, clerk 403, shared-DB 409 refuse-before-touch), browser
probe (`restore refuses on shared DB`: 409).

### frmArchiveData / frmImport / frmImportArchive / frmImportFromQB — OUT OF SCOPE (kb/15)

Not implemented, per the kb/15 dispositions (rows 63, 199–201):
frmArchiveData — legacy file-level archive/retention over the local
MDB; ERRS data is server-side, backup/retention is an infrastructure
concern. frmImport / frmImportFromQB — ERRS legacy migration is the
offline `tools/import_history.py` pipeline (kb/13), not an in-app
screen. frmImportArchive — server-side DB restore is infrastructure;
the in-app restore surface above covers the shop-local case.

## MIGRATIONS

- **0020** (`system-interchange-migration-0020.sql`, b86caf7): additive
  `CREATE TABLE IF NOT EXISTS`, no FKs — `export_marks`, `attachments`,
  `user_groups`, `user_group_members`, `user_group_permissions`,
  `screen_sorts`, `starting_numbers`.
- **0021** (`audit-action-widen-migration-0021.sql`, e0cc5f1
  convergence): widens `errs_audit_events.action` to VARCHAR(32) —
  the interchange audit actions (e.g. `qb-export`, `qb-uncheck`,
  `attachment-upload`) no longer fit the legacy VARCHAR(16).

## SECURITY EVIDENCE

- Owner-only gates: `/system/groups` + `/system/users`
  (PermissionInterceptor); restore/wipe/import/backup (`requireOwner`)
  — clerk probes get 403/409 before any side effect.
- Permission model: direct UNION group grants; owner override and
  deny-by-default preserved; `directModules()` for un-grouped grants.
- Audit: EngineAudit rows on export/uncheck/upload/delete/group
  operations/restore; action column widened (0021) so interchange
  verbs are not truncated.
- Attachments: entity allowlist proven before bytes are stored;
  extension+content-type allowlist; 10 MB cap; UUID storage names;
  sha256 per row.
- Restore/wipe: backup-first, one-transaction replay, H2 SET
  implicit-commit encapsulated (`inTxFkOff`).

## BROWSER VERIFICATION (real Chromium, CDP, port 8096 loopback-only)

24/24 PASS: login; 11 system page renders (hub, users, groups,
attachments, qb-export, qb-uncheck, peach-export, starting-numbers,
screen-sorts, data-utilities restore tab, settings policy tab); QB
export run (282) + `.iif` byte validation (sha, 282 TRNS lines) +
undo (282); attachment upload/download byte-exact/delete; group
create/member+permissions/delete; starting number set (25000); screen
sort drives the users grid (aria-sort descending) + reset; restore
refuses on the shared database (409, refuse-before-touch). Zero JS
console errors; the only console entry is the deliberate 409 network
log. Two template bugs found and fixed by browser probes (19d3fae): the
shared qb-export/peach-export page hardcoded the `<head>` title to
"Export To QuickBooks", and the Export Files download link rendered
literally through a broken Thymeleaf URL expression — both fixed and
re-verified by real link-driven downloads with byte validation (IIF +
peach TSV). The second, broader 37/37 probe (authz matrix incl.
inheritance revoke, IIF structural validation, settings save, restore
tab, record nav, zero-console-errors capture) is detailed in the
Verification section above.

## CLEANUP (shared dev DB 33080 / shop 363 + local artifacts)

Final state after both lanes' browser verification, all verified zero
by post-cleanup queries: probe users R8SYS-Owner/Clerk (829/830) and
the `r8browser` fixture (831) removed; all R8SYS/r8-browser groups with
their members and permissions removed (groups 93/94/101–113 across
probe runs); 104 audit rows (actors 829/830) and 35 (actor 831)
removed; every `export_marks` row for shop 363 removed (QB marks had
been undone, peach has no undo surface — marks cleared directly); the
16 `qb*` `shop_preferences` keys the settings probe planted removed;
all attachment rows removed and the on-disk storage directory empty;
`starting_numbers` / `screen_sorts` hold no fixture rows. All 14
probe-generated export artifacts (8 QBExport `.iif`, 6 PeachExport
`.txt`) were deleted from the worktree `exports/` directory. The
private 8096 dev instance (loopback-only, both relaunches) is stopped
and no listener remains. The Chromium probe browsers are stopped. The
working tree is clean; nothing was pushed.
