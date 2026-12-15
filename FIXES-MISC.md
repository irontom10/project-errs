# FIXES-MISC — Jesse QA feedback items 1–6

Branch `worker/fix-misc`, base `43fe0ec`. Outcome: **5 fix commits +
this report**; item 4 verified as already ported (no change needed).
Every fix was reproduced first (curl against a private instance on
port 8095 and/or direct SQL on errs_db_2), fixed minimally per
CONVENTIONS.md, and covered by a regression test. Full suite:
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test` → **403 tests,
0 failures, 0 errors, 0 skipped**. No pre-existing failures to list.
Nothing pushed, nothing merged.

## 1. Startup migration runner — `26fbeac`

**Reproduction.** Fresh `--experiment` shop: `PortableStore.initialize`
applies only portable-v1 + portable-auth-011, so the numbered pricing
migration never runs. `/system/pricing` showed
"Apply pricing migration 013 before configuring rates." on a fresh
experiment instance (logs-exp8095.log repro run).

**Fix.** `net.errs.portable.MigrationRunner` (InitializingBean) applies
the numbered migrations 003–013 in version order on every profile and
records them in `schema_migrations`. Idempotence does not rely on the
SQL alone: each migration carries a probe (table/column existence) and
an effect that is already present is **recorded without re-running** —
so the H2 baseline (portable-v1 bakes 003–010 inline) and the
hand-applied errs_db_2 (integrator applied 003–014 by hand; ledger only
knew 0001/0002/0012/0013) converge cleanly. Ledger version names
`0012_company_preferences` and `0013_pricing` reuse the integrator's
existing entries. The CLI import path (`AutosExchange.importShop`)
runs the same runner before the baseline fingerprint is taken.

**Migration classification** (audit of `src/main/resources/db/`):

| File | Class | Runner behaviour |
|---|---|---|
| `reminders-migration-003.sql` | ALTER ADD COLUMN + CREATE INDEX | auto, probe `maintenance_plans` |
| `customer-comments-migration-004.sql` | ALTER ADD COLUMN | auto, probe `customers.internal_comments` |
| `zip-codes-migration-005.sql` | CREATE TABLE IF NOT EXISTS | additive/idempotent |
| `customer-source-type-migration-006.sql` | ALTER ADD COLUMN | auto, probe `customers.customer_type` |
| `vehicle-catalog-migration-007.sql` | CREATE TABLE IF NOT EXISTS | additive/idempotent |
| `part-group-migration-008.sql` | CREATE TABLE + ALTER ADD COLUMN | auto, probe `part_groups` |
| `part-usage-migration-009.sql` | CREATE TABLE IF NOT EXISTS | additive/idempotent |
| `labor-track-migration-010.sql` | CREATE TABLE + ALTER ADD COLUMN | auto, probe `labor_track_types` |
| `auth-migration-011.sql` | ALTER IF NOT EXISTS + data UPDATEs | auto, probe `shop_users.is_owner` |
| `company-preferences-migration-012.sql` | CREATE TABLE IF NOT EXISTS | additive/idempotent |
| `pricing-migration-013.sql` | CREATE TABLE IF NOT EXISTS | additive/idempotent |
| `hist-ledger-repair-014.sql` | data repair (UPDATE journal_entries) | **manual** per DEPLOYMENT.md §3b |
| `auth-migration-001/002.sql` | pre-numbering baseline | not runner-managed |

**Verification.** Fresh experiment instance (8095): no pricing alert;
level save round-trips (A/fixed/85.00 → `?saved`, rate rendered);
customer pricing page clean. Dev MySQL errs_db_2: runner recorded
0003–0013 without re-running (all effects pre-existed). Tests:
`MigrationRunnerTest` (7 tests: fresh-shop convergence, baked-baseline
record-not-rerun, rerun idempotence, hand-applied-effect recording,
independent databases, zip seed ×2).

## 2. US ZIP seed + address autocomplete — `ef45ad2`

**Scope decision: zip + city/state, not street-level.** No suitable
on-disk dataset was found (checked the fedlog/gates/wix/parts data
dirs, /mnt/gamedrive, autos2000) and no clean FOSS street-level US
dataset emerged from a quick scan; GeoNames postal codes cover the
autocomplete need (city/state per zip).

**Dataset.** GeoNames US extract —
`https://download.geonames.org/export/zip/US.zip` (US.txt),
Creative Commons Attribution 4.0 (credit www.geonames.org), retrieved
2026-12-15. 41,488 unique zips (first row wins per zip; 2 placeless
rows dropped; military APO/FPO/DPO rows carry an empty state).
Vendored with a provenance header at
`src/main/resources/db/seed/us-zips.csv` (1.2 MB, offline-first —
nothing fetched at startup). Loaded once per database by the
MigrationRunner seed phase (ledger `0015_us_zip_seed`) via
INSERT IGNORE, so legacy imports (`tools/import_zipcodes.py`) and
shop edits win on conflict (regression-tested: a pre-existing 00501
"Legacy Zip" survives the seed).

**Autocomplete.** `static/scripts/errs-zip-autocomplete.js` — legacy
frmZipCodes autofill parity, non-destructive: on a 5-digit zip it
fills **empty** City/Region fields only, via the existing exact-match
API `/api/v1/zip-codes/lookup/{zip}`; unknown zips and offline
failures leave the form untouched. Wired into the three address
surfaces: customer detail address add-form, vendor form, shop
settings (shop address).

**Verification.** Dev DB shop 363: 41,502 zips (14 legacy rows kept);
`/system/zip-codes` renders the shared grid; lookup API returns
90210 → Beverly Hills/CA and 09001 → APO AA (empty state). Tests:
`MigrationRunnerTest` (seed loads once, keeps existing rows) +
`ZipCodesGridTest` (40k+ total, lookup JSON, all three forms wired).

## 3. Labor import verification — `84bfd58`

**Census** (errs_db_2 SQL + kb/13-history-import.md + kb/15-parity-matrix.md):

- `labor_codes`: **56 legacy codes imported**, each with `track_id`
  (kb/13: labor_codes 56). 3 legacy types skipped: LaborTypeID
  `67`/`72`/`PMI-A` with empty Title (NOT NULL constraint, kb/13).
- `labor_track_types` (shop 363): **56 legacy tracks** imported via
  migration 010 (kb/15 frmLaborTrackTypesSub: verified 10/10 +
  13/13) plus the lists-campaign grid tracks (`GTA-`/`GTB-`, test
  fixtures, zero code references by design).
- `labor_prices`: **224 imported** (56 codes × levels A–D, kb/13).
  The current 272 rows include shared-dev-DB test residue ("rate
  probe"/85.00 rows from grid tests).
- 194 `work_order_labor` rows remain unlinked because their
  LaborTypeIDs are absent from tblLaborTypes entirely (legacy data
  inconsistency, kb/13) — nothing to link them to.

**Gap found and fixed.** The legacy `frmLaborUpdate` carries
`cboLaborTrackTypes` (kb/07-vm-lab.md), but the ERRS add/edit forms
exposed no track assignment — tracks could only ever come from the
import. `createCode`/`updateCode` now accept a track (fail-closed:
unknown id → 400 "unknown labor track type", verified live with no
row created), the add form and codeform render a Tracking Type
select, and the codeform preselects the stored track.

**Verification.** Live: `/labor` carries both track selects (search
filter + add form); `/labor/1` preselects SUPERVISORY [10]; bad-track
POST → 400, zero rows. Tests: `LaborCodesGridTest`
(trackAssignmentOnCreateAndUpdate) + the four existing labor suites
green (13 tests).

## 4. Employees on the shared grid — verified, no change

Already ported by lists-r3 (`903eb72`): `/employees` and
`/appointments` run on the shared list grid — live search, advanced
filters (code/name/phone/hire date/active), `New Employee` toolbar,
per-row edit links, pagination, empty-state row. The mission's claim
of a singular `employee/` template directory is stale: only
`employees/` exists — the consolidation is complete. **Verification:**
live grid chrome ("Employee results" region, sortable Code/Name/Phone/
Hire Date/Active headers, 50 rows); `EmployeesGridTest` +
`EmployeesAppointmentsGridTest` green. No commit.

## 5. Customer import name choice — `1302754`

**Feature.** The setup import page now asks how to read the legacy
name fields:

- **Company names** (default, prior behaviour): CompanyName is the
  company; a blank name is a person.
- **Person names**: a name without a contact person is a person; only
  a name **and** a contact make a business.

The choice is offered as radios on `/setup/import`
(`ImportController.upload` param `customerNames`), applied in
`AutosImport`'s customer projection, and **persisted per shop**
(`shop_preferences.importCustomerNames`, written inside the import
transaction for audit). The CLI import (`--import-mdb`) defaults to
company.

**Applied to lists/detail.** The customer grid gained a sortable
**Type** column (Person/Business) so the imported kind is visible on
the list; the detail Type select already reflected the stored kind.

**Verification.** Live experiment instance imported the real legacy
MDB (`autos2000/autosdata_20260129_044001.mdb`, 596 customers) in
person mode: page 1 = 500 Business (name+contact records), page 2
shows the Business→Person transition where name-only records begin.
Dev DB: `kind:asc` sorts deterministically (page 19: 113 Business →
387 Person). Tests: `EnginePortableTest` (company default + person
choice, persisted pref) + `CustomerKindColumnTest` (grid column,
sort).

## 6. No internal PK leaks on vehicle surfaces — `f92c0a4`

**Audit.** Grid columns keep the asset key as a navigation value only
(`VehicleService.listColumns`: "The asset key stays a navigation
value (links), never a column"); ownership links, service history,
reminders and the vehicle catalog render business fields only. The
actual leak was the browser tab title: the head fragment received a
literal `'Vehicle'`/`'Vehicles'`, and the controller's model title
carried the raw PK — `"Vehicle 3453"`, `"Vehicles of customer 1"`.

**Fix.** Detail title uses the unit number (fallback: make + model,
fallback "Vehicle"); per-customer title uses the customer's company
or person name. `vehicle/detail.html` and `vehicle/list.html` now pass
`${title}` into `adaptiveHead` (precedent: `workorder/new.html`).
Kept as-is: the "Owner customer ID" / "Customer ID" numeric **form
inputs** — editable form values, not displayed keys.

**Verification.** Live titles: `Vehicle Grid Veh B…` (unit),
`Vehicles of customer Frito-Lay`, `Vehicle Search`. Test:
`VehicleGridTest.titlesUseBusinessIdentifiersNotInternalKeys`.

## HANDOFF

- **Forbidden files:** none touched. `git diff --name-only
  43fe0ec..HEAD` stays inside the owned packages
  (`internal/{customer,labor,vehicle,zipcode,system}`, `portable`,
  `db/seed`, `static/scripts`, corresponding tests) plus
  `vendor/form.html` and `system/{import,settings}.html`, which the
  mission assigned to items 2 and 5.
- **New config keys:** none. `importCustomerNames` is a
  shop_preferences row (reference data), not an
  `application*.properties` engine setting.
- **Shared dev DB changes** (engine operations, one-time, additive):
  shop 363 gained 41,488 seed zips (14 legacy rows kept → 41,502);
  `schema_migrations` now records 0003–0013 and 0015.
- **`hist-ledger-repair-014.sql` stays manual** (DEPLOYMENT.md §3b):
  data repair, not additive; the runner deliberately skips it.
- **Open data questions for Jesse:**
  1. The 3 skipped legacy labor types (67/72/PMI-A, empty Title) need
     a title policy before they can be imported.
  2. The 194 unlinked `work_order_labor` rows reference LaborTypeIDs
     absent from tblLaborTypes; linking them needs a data decision.
  3. Street-level zip scope deferred — revisit if a FOSS street-level
     US dataset becomes available.
