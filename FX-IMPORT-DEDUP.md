# FX-IMPORT-DEDUP — queue item fx-import-dedup-sweep

F10 sweep of every dedicated `exec()`/hand-written INSERT block in
`src/main/java/net/errs/portable/AutosImport.java` and
`AutosAccountingImport.java` against the non-PK unique keys, per
errs-dev-ops `references/defect-classes.md` F10 (binding method: the
legacy source must actually carry a duplicate to confirm a defect;
RED regression test per fix). Branch `worker/fx-import-dedup-sweep`,
base main @ 29261dc.

**Result: no new confirmed defect.** The two historical F10 kills
(`uq_vendor_code`, `uq_part_alias`) are both fixed in ancestors of
this branch and verified complete by this sweep. One SUSPECTED
(`part_groups`, report-only). Six MySQL-only unique keys go to
HANDOFF (schema parity; migrations forbidden to this lane). One
product-shaped note (`tblAPDetail` never imported). No code changes
were needed — the audit itself is the deliverable.

## Method

- **Site enumeration.** `AutosImport.java`: 14 INSERT/insertReturnKey
  statements across 13 logical blocks (lines 83–455: external_systems
  seed, generic TABLES loop, external_record_links,
  asset_customer_links, mdb_work_totals, customer_contacts,
  customer_addresses, price_levels seed, vendor_parts, part_prices,
  inventory_movements, part_groups, part_aliases ×2).
  `AutosAccountingImport.java`: 8 sites (lines 149–554:
  ledger_accounts chart, invoices, customer_payments + allocations,
  vendor_bills, vendor_payments + allocations, external_record_links;
  GL journals post through the shared `JournalPoster`).
- **Key cross-reference.** Every non-PK unique key of live
  `errs_db_2` (`information_schema.STATISTICS`) diffed by name against
  every file under `src/main/resources/db/` (portable-v1.sql,
  portable-auth.sql, all numbered migrations, seed).
- **Collation ground truth** (live `information_schema`):
  `part_aliases.alternate_number` = `utf8mb4_bin` (case-SENSITIVE);
  `part_groups.group_id` = `utf8mb4_unicode_ci` (case-INsensitive).
- **Empirical.** Both real corpora
  (`~/git/autos2000/autosdata_20260129_044001.mdb`,
  `~/home/irontom10/autosdata.mdb`) exported via
  `~/git/autos2000/tools/mdb.sh mdb-export` and analysed for
  per-table duplicates; live `--import-mdb` CLI runs against both
  into scratch dirs completed cleanly.

## CONFIRMED & FIXED

Two F10 defects, each confirmed by a real-data kill, each already
fixed in an ancestor commit of this branch. This sweep verified both
fixes are complete and correct; no further change was owed.

### F10-1 — `vendors.uq_vendor_code` (vendor_code) — fixed by ce24ae5

- **Kill:** live wipe-import attempt 2 (Dec 16; FIXES-AP.md):
  `Duplicate entry 'PARTS' for key 'uq_vendor_code'`. The Java port
  mapped `vendor_code` from legacy `LookupCode` — a category tag
  repeated across the data (236× "PARTS", 57× "Part's", 38× "parts"
  among 451 vendors).
- **Fix (in-repo, ancestor):** `ce24ae5` remaps
  `vendor_code ← VendorID`, the unique source column (kb/13 and
  `tools/import_history.py` agree). Not a seen-set guard — F10 is
  satisfied structurally: VendorID is unique per row, so no legacy
  row can violate the key.
- **Pinned:** `EnginePortableTest.vendorCodeIsTheVendorIdNotTheLookupCode`
  (fixture: two vendors sharing one LookupCode).
- **Sweep verification:** live import reports vendors 451/451 with all
  `vendor_code` values distinct (FIXES-AP verification section); the
  wipe path re-inserts `external_systems` as a single row per system
  code — no residual exposure.

### F10-2 — `part_aliases.uq_part_alias` (part_id, alternate_number) — fixed by 89a3f73

- **Kill:** Dec 17 wipe-import (5091-CUTLER-HAMMER): legacy
  `tblPartsAlt` repeats the same (part, value) — a repeated AltNumber
  row, or one row's AltNumber equalling another row's SKUNumber — and
  the second INSERT rejected mid-transaction, killing the import.
- **Fix (in-repo, ancestor):** `89a3f73` adds a seen-set guard in
  `partAlts` (AutosImport.java:435–458): `Set<String> seen` keyed on
  `part + "\u0000" + alt` and `part + "\u0000" + sku`; repeats skip and
  count as retained-only-in-source. Case sensitivity matches the
  column collation (`utf8mb4_bin` → case-sensitive set is correct).
- **Pinned:** `AutosImportPartsClusterTest` repeat-row fixture
  (landed-count assertion).
- **Sweep verification:** both corpora actually carry the duplicates —
  `tblPartsAlt` is the ONLY table in the dedicated set with repeats
  (50+ duplicate part/value pairs across the two MDBs); the live
  import on the duplicate-bearing corpus prints
  `tblPartsAlt: 1321 mapped, 28 retained only in source` and completes
  cleanly — the guard fires on real data (retained = full-duplicate
  rows plus rows whose PartID did not map).

## CONFIRMED, NOT FIXED

None. Every remaining site is safe against every non-PK unique key in
both profiles (MySQL live schema and portable/H2):

`AutosImport.java`:

- **external_systems** (`uq_external_system_code`): one row per system
  code, wiped and re-inserted per import; no legacy source rows.
- **Generic TABLES loop** (`insertReturnKey`): one insert per legacy
  row; the number/code keys (`parts.uq_parts_number`,
  `employees.uq_employee_code`, estimate/WO/PO number keys) all source
  from unique legacy columns — verified by corpus analysis and the
  live import's exact landed counts.
- **external_record_links** (`uq_external_key`, `uq_external_local`):
  one link per (system, external table, external id) by construction;
  **asset_customer_links**, **mdb_work_totals**: no non-PK unique keys.
- **customer_contacts / customer_addresses**: no non-PK unique keys.
- **price_levels seed** (`uq_price_levels_shop_code`): fixed A–D
  levels, seeded once per import run.
- **vendor_parts** (`uq_vendor_part`): `partSupply` emits at most one
  row per part (vendor resolved via `ref`, one `tblParts` row per
  part); `vendor_part_number` stays NULL.
- **part_prices / inventory_movements**: no non-PK unique keys.

`AutosAccountingImport.java`:

- **ledger_accounts chart** (`uq_ledger_account_code`): SELECT-by-code
  before INSERT; existing rows are reused via `chartIds`.
- **GL journal** (`uq_journal_number`, `uq_journal_source`):
  `JournalPoster.post` + `link()` + `ErrsException.Duplicate` catch →
  `glExisting` (AutosAccountingImport.java:283–287).
- **invoices** (`uq_invoice_number`, `uq_invoice_customer_pair`): one
  header insert per legacy AR header, link-guarded; the customer pair
  is structurally 1:1 per invoice.
- **customer_payments / vendor_payments** (`uq_*_payment_ref`,
  `uq_*_payment_owner_pair`): reference and owner resolved through
  lookups against the linked/inserted rows; one payment per legacy
  payment row.
- **allocations**: child rows keyed by the parent payment id.

NULL note: both engines' unique keys permit multiple NULLs, and every
keyed column above is either NOT NULL or importer-supplied.

## SUSPECTED (report-only)

### `part_groups` composite PK (shop_id, group_id) — `groups()` unguarded

- **Shape:** AutosImport.java:393–422, dedicated `tblPartGroup` block,
  raw INSERT per row, no guard. If the legacy source ever repeats a
  GroupID, the second INSERT violates the composite PK mid-transaction
  — the same kill shape as the partAlts incident. `shop_id` is
  constant per run, so in-run uniqueness reduces to `group_id`.
- **Why not confirmed:** the binding F10 method requires the legacy
  source to actually carry the duplicate (with a RED test
  reproducing the real failure). Both available corpora are clean on
  `tblPartGroup` — no exact, case-insensitive, or padded duplicates
  (mdb-export analysis) — and no historical kill ever named this key
  (the eight wipe-import attempts died on seven other causes).
- **Why not fixed anyway:** a guard without a confirmed duplicate is
  speculative code; and it would have to case-fold
  (`part_groups.group_id` is `utf8mb4_unicode_ci`, unlike
  `part_aliases`' `utf8mb4_bin`).
- **What would confirm:** any legacy MDB carrying a repeated GroupID
  (or a real-data-shaped fixture) → RED fixture first, then a
  seen-set on trimmed `group_id`, case-folded.
- **Note for fx-import-labor-types:** that lane adds dedicated
  mappings in the same file — same F10 discipline applies to any new
  block it lands.

## HANDOFF (integrator / other lanes)

### Schema parity — six MySQL-only unique keys (migrations out of lane)

Name-based diff of every live non-PK unique key against every file
under `src/main/resources/db/`: six keys are enforced by live MySQL
`errs_db_2` but exist in NO migration and NOT in portable-v1.sql.
Portable/H2 does not enforce them; every importer guard above is
profile-neutral (safe on both). Integrator decision: add the keys to
a migration + the portable baseline (every insert path must then
honor them — the two importer fixes already do), or drop them from
live MySQL.

| Key | Columns | Importer-side status |
|---|---|---|
| `vendors.uq_vendor_code` | vendor_code | fixed by remap (ce24ae5); divergence already flagged in BUGS-modules.md |
| `part_aliases.uq_part_alias` | part_id, alternate_number | guarded by seen-set (89a3f73) |
| `vendor_parts.uq_vendor_part` | vendor_id, part_id, vendor_part_number | structurally safe (one row per part; number NULL) |
| `customer_payments.uq_customer_payment_ref` | shop_id, reference | legacy-sourced reference, one insert per payment |
| `vendor_payments.uq_vendor_payment_ref` | shop_id, reference | same |
| `journal_entries.uq_journal_source` | shop_id, source_kind, source_reference | Duplicate catch + link in `gl()` |

Naming note (parity holds, cosmetic only):
`work_order_charges` (work_order_id, line_number) is named
`uq_wo_charge_line` in MySQL but carries an unnamed
`UNIQUE(work_order_id,line_number)` in portable-v1.sql.

### `tblAPDetail` — dedicated-listed but never imported

AutosImport.java:127–131 includes `tblAPDetail` in the `dedicated`
set (excluded from the "retained only in source" report), but no
block ever maps it: AP detail lines are silently dropped at import.
Not an F10 defect (nothing inserts, nothing can violate a key) —
product call for Jesse: import them, or document as out of scope.

## PRE-EXISTING TEST FAILURES

Full suite under `flock -w 7200 /tmp/errs-tests.lock ./mvnw test`:
**794 run, 7 failures, 0 errors** (base 29261dc). None attributable
to this lane — the lane changes no code; its only diff is this file.

1. **The two known red-at-HEAD tests are now GREEN.**
   `VehicleWritePathTest.oversizedVehicleFieldsAreRejectedAtTheEdge`
   (7/7) and `ZipCodesGridTest.customerAddressFormWiresZipAutocomplete`
   (8/8) passed in this run. The ambient state that kept them red —
   QA-OFFICE FX-1: "the Dec 17 10:55 wipe-import died pre-fix ...
   Shop 363 is empty pending the owner's Wipe & Import re-run ...
   Owner-gated" — has been resolved: the re-run completed between the
   FX-BILLING suite run and this one (evidence: `external_record_links`
   0 → 141,339; `mdb_baseline` 96 rows; shop 363 `customer_payments`
   13,934 rows).

2. **Seven transient full-suite collisions** — the same attribution
   class as FX-BILLING's `EngineReportsArMktFixTest` note ("transient
   full-suite collision; GREEN alone under the lock"). Verified GREEN
   alone under the lock: `ApPaymentsGridTest`, `RemindersGridTest`,
   `WorkOrderLaborRemindersTest` → **12/12, 0 failures**.
   - `WorkOrderLaborRemindersTest` ×5: `plantWo` requires one active
     global `labor_codes` row (no shop scope). Consistent with the
     re-run's DB_WIPE having cleared the legacy manual fixtures that
     previously satisfied it in every suite run: the suite's own
     seeders are run-scoped and self-cleaning (`LaborCodesGridTest
     .cleanup` deletes `code LIKE run%`), so ordering can leave the
     table momentarily empty at probe time.
   - `ApPaymentsGridTest.columnFiltersFeedTheSharedPredicate` and
     `RemindersGridTest.dueRemindersRenderTheSharedGrid`: shared
     dev-data expectations (shop-363 AP payments; a reminder row
     rendering the Mark Sent action) colliding with suite-order WIP
     in the shared DB.
   - All green against the current DB state when run alone.

## VERIFICATION LOG

- `./mvnw -q test-compile` — green.
- Import test classes under the lock
  (`AutosImportPartsClusterTest`, `AutosAccountingImportTest`,
  `AutosImportCommissionAltTest`) — 7 tests, 0 failures.
- Live `--import-mdb` CLI against both real MDBs into scratch dirs —
  both complete cleanly; the accounting carry-over posts GL/AR/AP
  without error; duplicate-bearing run prints
  `tblPartsAlt: 1321 mapped, 28 retained only in source`.
- Corpus duplicate analysis: only `tblPartsAlt` carries duplicates;
  `tblPartGroup`, `tblGLChartofAccounts`, `tblARPaymentDetail`,
  `tblAPHeader`, `tblAPPayments` clean on exact/case-insensitive/padded
  comparisons.
- Full suite under the lock: 794 run, 7 failures — all attributed away
  from this lane (see PRE-EXISTING TEST FAILURES); the two known
  red-at-HEAD tests are now green after the owner's wipe-import re-run,
  and the seven collisions are green alone under the lock (12/12).
  Zero code changes in this lane → regression-free.