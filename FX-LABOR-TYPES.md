# FX-LABOR-TYPES — queue item fx-import-labor-types

Map the legacy labor master (tblLaborTypes, tblLaborTrackTypes) into
ERRS's `labor_codes` / `labor_track_types` / `labor_prices` and wire
`work_order_labor.labor_code_id` through the mapping. Branch
`worker/fx-import-labor-types`, base 9eb567d (merge of the
FX-sweep-parts lane). One commit: `d0f63ed` (fix + regression test).
Files touched: `AutosImport.java` + new
`AutosImportLaborTypesTest.java` — no forbidden file needed.

**Result: mapping confirmed and fixed.** RED before the fix
(`expected: <2> but was: <0>`), GREEN after; full suite 800/800 under
lock. No pre-existing failures.

## Legacy research (provenance first)

- **Live shop 363 is populated** (owner re-ran Wipe & Import: 15,315
  work orders, 1,446 customers, mdb_source=1), yet
  `external_record_links` carries **zero** rows for
  `tblLaborTypes` and `tblLaborTrackTypes` at every probe (observed
  12:24 and 12:36; shared DB grew 66 → 99 `labor_codes` rows between
  probes from app entry and FKC-* fixtures — 3 still carry the FKC
  prefix). Provenance established: **every labor row in the live DB is
  app-entered or test fixture; none is legacy.** The gap was real, not
  a miscount.
- **Legacy schemas** (kb/03-db-schema-raw.sql, MDB-verified):
  - `tblLaborTypes` (59 rows in snap20): `LaborTypeID` Text(6),
    `LaborTrackID` Text(15), `Title` Text(40), `Desciption` Memo(255)
    — the legacy typo column — `LaborRateA–D` Currency, `Taxable`
    Boolean, `Hours` Double, `LTotal` Currency, `Update` Boolean,
    `CLinkCode` Long.
  - `tblLaborTrackTypes` (56 rows): `LaborTrackID` Text(50),
    `LaborDesc` Text(50), `Account` Text(50), `LaborRate` Currency.
- **Price source field: `LaborRateA–D` are the A–D price tiers.** The
  corpus settles it — `MACHINE/FAB WORK, LATHE/MILL` carries
  85/100/105/**135** and the WO labor dropdown showed LATHE/MILL at
  **$135.00** (tier D). kb/13's import census confirms: labor_codes
  56, labor_prices 224.
- **Tracking-type FK resolution: free text, tolerated dangling.**
  `tblLaborTypes.LaborTrackID` → `labor_codes.track_id` verbatim;
  legacy tolerated empty and unresolved refs (migration-010 header;
  the Python reference importer `tools/import_labor_track_types.py`
  does the same). `tblWOLabor.LaborTypeID` is Text(50) in the MDB and
  resolves against `labor_codes.code` by string equality.
- **Corpus hygiene (snap20, both tables):** 0 duplicate
  LaborTypeID/LaborTrackID under raw/strip/casefold; 0 keys with
  surrounding whitespace; 3 blank-Title rows (`'67'`, `'72'`,
  `'PMI-A'`); 2 blank LaborTrackIDs; all four rate columns non-zero
  non-negative; Hours non-negative; every track's Account/LaborRate
  empty/zero. kb/13: 194 `tblWOLabor` lines carry a LaborTypeID with
  no ERRS target (e.g. `72`, `4100`, `7201`) — today those lines
  import with `labor_code_id` NULL forever.

## CONFIRMED & FIXED

1. **tblLaborTypes never imported** → `labor_codes` had no legacy
   rows (provenance above). Fixed via the generic TABLES loop,
   ordered **before** `tblWOLabor` so the line-level FK resolves:
   `title`←Title, `description`←Desciption, `code`←LaborTypeID
   verbatim in `project()` (the generic loop never inserts key
   columns), `default_hours`←Hours via `Money.fitWidth(10,3)`
   HALF_UP (null stays null), `taxable`←Taxable, `active`=TRUE
   (legacy carries no Active flag; reference importer hard-codes
   TRUE), `track_id`←LaborTrackID when non-blank. Blank-Title rows
   return false from `project()` and stay in source — the 3 snap20
   rows, matching kb/13's 56-of-59 census.
2. **`work_order_labor.labor_code_id` never populated** → 194 lines
   lost their code link, and the WO view + 5 report families
   LEFT JOIN labor_codes on it. Fixed in the `work_order_labor`
   case: `ref("labor_codes", r.get("LaborTypeID"))`; unmapped/
   blank-Title/unknown codes stay NULL.
3. **tblLaborTrackTypes never imported** → `labor_track_types` held
   only app-entered rows. Fixed via a dedicated `laborTracks()`
   exec() block — composite PK `(shop_id, track_id)` cannot take
   `insertReturnKey`, so rows land with an **F10 seen-set guard**
   (case-folded: the key is `utf8mb4_unicode_ci`; a repeat would
   violate the PK mid-transaction). `LaborDesc`/`Account` trim to
   the NOT NULL `''` default and `LaborRate` coalesces to 0 —
   exactly the Python reference's rules. `tblLaborTrackTypes` joins
   the dedicated-table skip set so the generic loop ignores it.
4. **Price tiers** → dedicated `laborPrices()` per landed code:
   `LaborRateA–D` → `labor_prices` against the shop's seeded A–D
   `price_levels` (`seedPriceLevels()` runs before the loop). Zero
   tiers stay out, negatives violate `ck_labor_rate` and stay out,
   nulls stay out; `fitWidth(19,4)` HALF_UP. F10-safe structurally:
   one row per (code, level) — a repeated LaborTypeID aborts at
   `uq_labor_code` before tiers run, and the four tiers are distinct
   levels (no seen-set needed; the fixture pins the tier rules).

## CONFIRMED, NOT FIXED

- **Live shop 363 still lacks the legacy labor rows** — the owner's
  Wipe & Import ran before this fix landed. The rows appear on the
  **next owner wipe-import**; nothing in this lane re-imports live.
  (Stated precisely per the driver-corrected dispatch facts.)
- `tblLaborTypes.LTotal`, `Update`, `CLinkCode` have no ERRS
  columns (billing math happens at posting time, kb/08 §2.2) —
  out of scope, not a defect.
- The "Employee Rates" pane in the legacy screenshot is an ERRS UI
  grouping, not a legacy table: the MDB carries no employee-rate
  table (`tblEmployees`, `tblEmpTimeClock`, `tblEmpTransType`,
  `tblWOLaborEmpTime` only), and `LaborService` documents rates as
  work_order_labor snapshots. No gap.

## SUSPECTED

- **`uq_labor_code` is case-insensitive and the generic loop
  hard-fails on duplicate keys** (`throw new IOException("Duplicate
  key…")`). A future corpus carrying `abc`/`ABC` codes would abort
  the whole import. snap20 has 0 casefold duplicates, so per F10
  discipline (legacy source must actually carry the duplicate) this
  stays SUSPECTED, not fixed. Same mechanism and risk as every
  existing generic mapping — not a regression introduced here.
- **Track seen-set is first-wins** on case variants with different
  descriptions (`TRK-A` vs `trk-a`). Consistent with legacy Access's
  own case-insensitive keys; snap20 carries 0 repeats; the fixture
  pins the guard, not the choice.

## HANDOFF

- **Owner action:** re-run Wipe & Import on shop 363 so the legacy
  labor master lands (56 codes + 224 tier prices + 56 tracks
  expected, per kb/13's census of the same corpus).
- **Export round-trip:** `AutosExchange.sync()` round-trips only
  TEXT-type editable columns, so `title`/`description` carry back to
  the MDB while `default_hours`/`taxable`/`active`/`track_id` and
  the `labor_prices` tiers do not — the same text-only rule every
  existing mapping lives under. Not a regression; noted for any
  future export-parity lane.
- **Dev-tool duplication:** `tools/import_labor_track_types.py`
  (autos2000 repo) remains the standalone Python path; the Java
  importer now covers the same mapping inside the app. The Python
  tool trims `LaborDesc`/`Account`/keys exactly as this fix does —
  behaviour aligned, no divergence.

## PRE-EXISTING TEST FAILURES

**None.** Full suite under lock: `flock -w 7200 /tmp/errs-tests.lock
./mvnw test` → **Tests run: 800, Failures: 0, Errors: 0, Skipped: 0**
(BUILD SUCCESS, 01:31). Sibling import tests (13 across
AutosImportPartsCluster/AutosImportCommissionAlt/AutosAccounting/
AutosExchangeFingerprintCompat/DataUtilityQbImport) pass unchanged
after the `work_order_labor` case edit.

## Test evidence

`AutosImportLaborTypesTest` (H2 CLI path, fresh portable store,
jackcess fixtures via `addRow`):

- **RED:** fix stashed → `expected: <2> but was: <0>` (no tracks
  land without the fix).
- **GREEN:** exact-repeat + case-variant tracks collapse to one row
  (F10 seen-set); distinct track carries Account + LaborRate;
  full tier row lands 4 prices with LaborRateD = 135.0000;
  zero/negative/null tiers stay out; blank-Title row (`PMI-A`)
  skipped with no link; blank track stays unset; dangling track ref
  (`GHOST-TRK`) lands as free text and resolves to nothing on the
  LaborService join shape; resolved track joins to its description;
  WO line `LaborTypeID=100` resolves through
  `work_order_labor.labor_code_id`, skipped `72` and unknown `9999`
  stay NULL; Hours→default_hours DECIMAL(10,3), null Hours stays
  null, Taxable carries, imported codes active.
