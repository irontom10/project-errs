# FX-PARTS-KITS.md — tblPartsKits import (fx-import-parts-kits)

Queue item: Import tblPartsKits after the data-quality decision
(duplicate pairs + Quantity=0 collide with PK and ck_part_kit_qty —
coverage-audit HANDOFF). Lane branch `worker/fx-import-parts-kits`,
cut from main `b2ee154`.

## CONFIRMED & FIXED

### 1. The 7-row census — verified against the live MDB

Probed `~/git/autos2000/autosdata_20260129_044001.mdb` read-only via
jackcess 4.0.7 (2026-12-17); every row dumped with every column. Count
matches `kb/db-rowcounts.txt:51` (7) and the schema matches
`kb/03-db-schema-raw.sql:809-816` (ID Long Integer, PartNumber
Text(255), KitPartNumber Text(255), Quantity Long Integer, UsePart
Boolean NOT NULL). The Python reference lists tblPartsKits as explicitly
out of import scope (`tools/import_history.py:2442`) — the driver's
"import gap, not data loss" framing is confirmed: zero AutosImport
mapping existed before this lane.

Legacy model (corpus `kb/corpus/Autos2000-mde-str16.txt`): the frmParts
"Associated Items" subform / frmPartsKits maintenance form reads the
table verbatim (`SELECT ID, PartNumber, KitPartNumber, Quantity,
UsePart FROM tblPartsKits`, kb/05-query-sql.sql:477); **PartNumber is
the kit part, KitPartNumber the component** — the implicit join
`tblParts.PartID = tblPartsKits.KitPartNumber` (corpus:83956) and the
frmPartsKits component combo `cboPartID` reading
`SELECT PartID, PartDescription, RetailPrice FROM tblParts` (corpus
:24904-24955) both put the component side on real parts; the WO-detail
kit expansion matches the kit side by part-number text
(`(tblPartsKits.PartNumber)=txtTempPartID`, corpus:83956).

| ID | PartNumber (kit) | KitPartNumber (component) | Qty | UsePart | Disposition on the live MDB |
|---|---|---|---|---|---|
| 7 | +1200/99 | +1200/2000 | 0 | false | retained — Quantity=0 (ck_part_kit_qty) **and** both sides unresolvable |
| 8 | +1200/99 | +1200/2001 | 0 | false | retained — same |
| 9 | +1200/99 | +1200/2002 | 0 | false | retained — same |
| 10 | +1200/99 | +1200/2003 | 0 | false | retained — same |
| 11 | FLUID | +1400/2000 | 2 | false | retained — both sides unresolvable (keep-first winner of the duplicate pair; would land qty 2 if the parts existed) |
| 12 | FLUID | +1400/2000 | 1 | false | retained — duplicate pair (F10 keep-first: ID 11 wins, never the sum 3) **and** both sides unresolvable |
| 13 | FLUID | +02DATABOOK | 1 | false | retained — both sides unresolvable (would land qty 1 if the parts existed) |

Audit-claim verification, row by row:

- **"duplicate (PartNumber, KitPartNumber) pairs (FLUID/+1400/2000
  twice)"** — CONFIRMED: ID 11 (qty 2) and ID 12 (qty 1). The two rows
  carry *different* quantities, so keep-first vs sum is a real decision
  (RECOMMENDATION §1), not a formality.
- **"Quantity=0 rows"** — CONFIRMED: ID 7–10, four rows, all on the
  `+1200/99` kit.
- **New facts the audit did not carry**: (a) **all seven rows are
  UsePart=false** (the legacy "Use Item" flag is unchecked on every
  row — see RECOMMENDATION §3); (b) **none of the eight distinct part
  numbers the rows reference resolves against the live tblParts**
  (11,438 rows iterated): zero exact matches, zero trimmed /
  case-insensitive matches, zero substring matches for `FLUID`,
  `+1200/99`, `+1200/2000`…`+1200/2003`, `+1400/2000`, `+02DATABOOK`.
  The PK/check collisions are real, but the dominant retention reason
  on this MDB is unresolvable references on both sides — cleaned
  quantities alone would still land nothing (SUSPECTED §3).

### 2. Reader surface — what the import must fill

`PartService.partDetail` queries `part_kit_components` joined to parts
(`SELECT kc.component_part_id, cp.part_number, cp.description,
kc.quantity ... WHERE kc.kit_part_id = ? ORDER BY cp.part_number`,
PartService.java:470-476) into the `PartDetail.kitComponents` list,
rendered by `templates/internal/pages/parts/detail.html` as the
**Kit Components** section (:158-191, "Not a kit (no components)"
empty state) with add/remove forms through `PartsApiController`
(`GET/POST /parts/{id}/kit-components`, `DELETE .../{componentPartId}`)
and `PartsPageController` (:178-190). **The parts module is the only
consumer** — grep-verified: no workorders/engine code reads
`part_kit_components`; there is no WO-side kit expansion in ERRS. The
import fills exactly this surface: the part-detail kit list is the
parity target for the legacy unfiltered Associated Items view.

### 3. Mapping written — `AutosImport.java`, commit `1fa42ba`

Dedicated `partKits(db)` block, called after `partAlts(db)` (the parts
land in the generic TABLES loop before every dedicated block, so the
`ref("parts", ...)` map is populated — ordering verified against
`read()`); `"tblPartsKits"` added to the `dedicated` set so the census
prints the block's own mapped/retained line instead of a second
retained-only line. Mechanics:

- **Composite PK → exec(), not insertReturnKey** (the part_groups
  precedent): the generic TABLES loop would throw "insert produced no
  key" on `part_kit_components` (PK `(kit_part_id, component_part_id)`,
  portable-v1.sql:261-270).
- **Text→id resolution** through the importer's parts map
  (the altVendors precedent): both sides trimmed, `ref("parts", text)`;
  an unmatched side (either) keeps the row in source — the clockPunches
  employee-resolution rule. No case-folding needed: resolution is exact
  text→id, and two distinct texts can never resolve to the same id (the
  generic loop rejects duplicate raw PartIDs), so the id pair is the
  true PK key.
- **F10 seen-set on the resolved `(kit_part_id, component_part_id)`
  id pair — keep-first.** A repeated pair would violate the PK
  mid-transaction; the live FLUID/+1400/2000 repeat is exactly this
  class. Keep-first never fabricates: the landed quantity is the first
  occurrence's (2), never the sum (3).
- **Guard order: validity before dedup.** Blank side, unmatched side,
  self-reference (`ck_part_kit_no_self`), null or ≤0 quantity
  (`ck_part_kit_qty` — the tblWOParts/estimate-line zero-skip rule) are
  checked *before* the seen-set, so a zero-quantity first occurrence
  does not block a valid repeat of the same pair (the test pins it:
  ORDERKIT qty 0 then qty 5 lands the 5).
- **UsePart dropped** — disposition and rationale in RECOMMENDATION
  §3; the column proposal is in HANDOFF. No migration added
  (forbidden without Jesse).
- **No external_record_links entries** (the part_groups/part_aliases
  precedent: `AutosExchange.sync()` only walks the TABLES mappings, so
  a kit link would have no consumer).

### 4. Regression test — red → green

`AutosImportPartsKitsTest` (new): runs the real importer
(`AutosExchange.importSnapshot`) against a fresh portable store — the
CLI path, like AutosImportAltVendorsTest/AutosImportBankingCwTest. It
never touches the shared dev DB or shop 363 (per-run TempDir store, so
no fixture cleanup is needed). Fixtures via jackcess in-test:

- **The live 7 rows verbatim** (ID/PartNumber/KitPartNumber/Quantity/
  UsePart exactly as probed), with the referenced parts supplied in the
  fixture tblParts so the duplicate-pair and Quantity=0 guards are
  exercised on the real shapes (the live tblParts resolves none of
  them — the fixture isolates the rule from the data loss).
- Guard shapes: unresolvable kit side (GHOSTKIT), unresolvable
  component side (NOSUCHCOMP), self-reference (SELFKIT), null
  quantity, blank component, and the zero-quantity-first / valid-repeat
  ordering pair (ORDERKIT 0 → 5).

Assertions: exactly 3 rows land (FLUID/+1400/2000 qty 2 keep-first —
pinned as *not* the sum 3; FLUID/+02DATABOOK qty 1; ORDERKIT/FLUID
qty 5); zero rows for the four Quantity=0 live rows; zero self-
reference; zero NOSUCHCOMP; zero `external_record_links` for
tblPartsKits.

- **RED** (before the mapping): `AutosImportPartsKitsTest:168 —
  expected: <3> but was: <0>` (part_kit_components empty).
- **GREEN** (after commit `1fa42ba`): 1/1.

### 5. Suite result

Full suite under the lock (`flock -w 7200 /tmp/errs-tests.lock
./mvnw test`), 2026-12-17: **874 tests, 2 failures + 3 errors** — the
five documented base-pre-existing failures, reproduced identically at
base `b2ee154` in a detached worktree under the same lock (the banking
lane's FX-BANKING-CW.md §5 set):

1. `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142` —
   pre-existing (wo-edit lane report db2146f).
2. `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`
   — time-of-day clock-divergence (DEPLOYMENT §3 19:00–midnight
   window); this run at 23:15 EST is inside it.
3–5. `EngineReportsCustomerSelectorTest` × 3 — "Customer population
   exceeds 10000 rows": the shared dev DB's global `customers` table
   (DEPLOYMENT §8: no shop_id) is past the report selector's 10k cap.

None is this lane's to fix (domains: workorders UI, banking reports,
environmental data growth). No other failure; `AutosImportPartsKitsTest`
green inside the suite run.

### 6. Live verification — research MDB, scratch CLI run, shop 363 NOT touched

`java -cp target/classes:... net.errs.ErrsApplication --import-mdb
<copy-of-research-MDB> <scratch-dir>` (the timeclock/banking-lane
pattern): the full import completed cleanly on the real MDB
(11,438 parts landed), printing **`tblPartsKits: 0 mapped, 7 retained
only in source`** — the honest disposition of §1. Direct H2 queries on
the scratch store: `part_kit_components` 0 rows, `external_record_links`
for tblPartsKits 0 (by design). The MySQL dev DB (shop 363) was never
opened by any step of this lane: the test uses a per-run portable
store, and the CLI run writes only the scratch H2 directory.

### 7. No retro-fill

Importer changes never retro-fill an existing shop (CONVENTIONS.md
§5). `part_kit_components` is not in `ImportController.SEED_TABLES`,
so the data-utilities wipe clears it and the next import refills it —
**the kits fill on the owner's next Wipe & Import.** On the current
research MDB that refill is 0 rows (§1); the mapping's value is the
closed import gap (tblPartsKits now carries a documented disposition
instead of falling through the census) and correct landing on any
corrected or future shop MDB.

## RECOMMENDATION — the dedup/zero-qty rule (Jesse's call)

### 1. Duplicate (PartNumber, KitPartNumber) pairs: keep-first (implemented) vs sum vs drop

Evidence: the only live duplicate is FLUID/+1400/2000 — ID 11 qty 2
then ID 12 qty 1 (different quantities, both UsePart=false). Three
readings of the pair:

- **keep-first (implemented)** — lands qty 2. The importer-wide F10
  default (payTypes, partAlts, laborTracks, cannedLines, woSublets all
  keep-first); never fabricates a number nobody typed; deterministic
  (table/ID order).
- **sum** — lands qty 3. Fabricates a total the shop never entered:
  if ID 12 is a re-entry or correction of ID 11 (plausible — the
  quantities differ), summing double-counts. Only correct if the shop's
  habit was additive re-entry, which nothing in the data establishes.
- **drop-both** — lands nothing for the pair. Loses the association
  entirely on a pair whose existence is unambiguous; strictly worse
  than keep-first unless the pair is known-bad.

Recommendation: **keep keep-first**. If Jesse knows the entry habit
(re-entry/correction vs additive), sum or keep-last is a one-line
change in `partKits()` — but it is a product decision about the
shop's data, and the report is the place it gets made. Note the live
impact is nil either way (the pair is unresolvable, §1); the rule
matters for corrected/future MDBs.

### 2. Quantity=0 rows: retain in source (implemented)

`ck_part_kit_qty` (quantity > 0) is a hard ERRS constraint and a
zero-quantity component is meaningless (the part-detail list would
show "0 of nothing"). No clamping to 1, no drop-with-fabrication —
the four live rows (ID 7–10) stay "retained only in source", the same
disposition as the tblWOParts zero-skip and the estimate-line rule.

### 3. UsePart: dropped on import (implemented) — rationale

What legacy does with it (corpus evidence):

- frmPartsKits labels the checkbox **"Use Item"** (corpus:24914-24930
  region, the form's Detail band).
- Its only *behavioral* consumer is the frmWODetail kit expansion,
  which filters `UsePart=-1` — only checked components expand into WO
  lines (corpus:83956).
- Unchecked rows are not hidden: `qryPartsKitsUncheck` + the prompt
  "There are kit items associated to this part would you like to view
  them now?" (corpus:75845-75854) surface them on demand, and the
  Associated Items subform's record source is unfiltered (kb/05:477).
  (The three PartsKits queries' SQL is not exposed in the MDE corpus —
  CONFIRMED, NOT FIXED §2.)

Why dropping the flag is the honest import: ERRS has **no WO-side
expansion** (§2) — `part_kit_components` is read only by the part
detail's Kit Components list, which is the parity target for the
*unfiltered* Associated Items view. Presence in ERRS asserts "this
association exists", which is true of every legacy row (the shop
entered it; the flag only gated auto-expansion that ERRS does not
perform). Landing only UsePart=true rows would have made the import a
no-op on the live MDB *and* on any all-unchecked MDB, hiding real
associations from the one surface that reads them.

Risk carried forward: if ERRS ever builds WO-side kit expansion, an
expansion over `part_kit_components` alone would auto-expand
components the shop excluded (all 7 live rows are unchecked). That is
the HANDOFF column proposal below — a decision for the expansion
build, not a reason to distort the import now.

## CONFIRMED, NOT FIXED

- **The 7 live rows stay in source.** Not fixable in the importer:
  every referenced part number is absent from tblParts (exact,
  trimmed/case-insensitive and substring probes all zero). Creating
  placeholder parts or clamping quantities would fabricate data — the
  importer's standard disposition is source retention, and the census
  now prints it honestly (`tblPartsKits: 0 mapped, 7 retained only in
  source`). Fix path: the owner supplies corrected data (parts
  re-created or kit rows retargeted), or accepts retention.
- **No retro-fill of shop 363** — by design (§7); the dev DB keeps its
  current (empty) `part_kit_components`.
- **qryPartsKitsAssc / qryPartsKitsAppend / qryPartsKitsUncheck SQL**
  — names only in `kb/04-mde-objects.tsv:1244-1246`; the MDE does not
  expose their definitions in the corpus. The UsePart semantics rest
  on the form-level evidence (frmWODetail filter, the uncheck prompt,
  the unfiltered subform record source), not on the queries themselves.
- **tblPartsKits.ID is not imported** — no ERRS counterpart column;
  ERRS keys the association on the resolved part pair (the same
  disposition as legacy LineNo columns ERRS re-numbers itself). Not a
  gap.

## SUSPECTED

- **Why the kit rows reference nonexistent parts.** `FLUID` reads as a
  descriptive label, not a part number, and the `+1200/99` family
  looks like the shop's real part-number format yet is absent from
  tblParts. Hypothesis: the associations were entered against parts
  later deleted (or speculatively, before the parts existed). Unconfirmed
  — the MDB carries no deleted-parts audit (tblDeletedWorkOrders covers
  WOs only) and jackcess shows no row history. Would confirm: owner
  knowledge of the FLUID/+1200 kits, or an older MDB snapshot whose
  tblParts still carries those numbers.
- **Whether ID 12 (qty 1) is a correction of ID 11 (qty 2).** The
  differing quantities on one pair suggest re-entry, but the table
  carries no timestamps and ID order is the only sequence. Would
  confirm: the owner's entry habit (feeds RECOMMENDATION §1).
- **The audit's framing is accurate but incomplete.** "Collide with
  the composite PK and ck_part_kit_qty" is true (ID 11/12 vs the PK;
  ID 7–10 vs the check), but on this MDB the dominant retention reason
  is the unresolvable references (§1) — a quantities-only cleanup would
  still land 0 of 7. Would confirm: nothing further to probe; the
  resolution probe above is exhaustive for the live tblParts.

## HANDOFF

- **Schema proposal (do not apply unilaterally):
  `part_kit_components.use_part BOOLEAN NOT NULL DEFAULT TRUE`** —
  only if/when WO-side kit expansion is built (legacy parity: the
  frmWODetail `UsePart=-1` filter, `qryPartsKitsUncheck`, the "view
  them now?" prompt). Until then the dropped flag loses nothing (no
  ERRS consumer, §RECOMMENDATION 3). Importer change when decided:
  one column in the `partKits()` insert + the seen-set unchanged.
- **Parts-module parity gap (outside this lane):** the coverage matrix
  (`kb/11-coverage-matrix.md:257-259`) lists frmPartsKits /
  frmPartsKitsMain / frmPartsKitsSub as pending for
  `net.errs.internal.parts`. The part-detail Kit Components section
  covers the viewer side; the WO-detail flow (kit prompt + expansion +
  append-to-WO, legacy `qryPartsKitsAppend`) has no ERRS surface. That
  is a workorders/parts product decision, not an import one.
- **Importer-wide resolution caveat (pre-existing, integrator's):**
  32 of 11,438 live tblParts PartIDs carry surrounding whitespace. The
  parts import trims `part_number` for display/search, but the ids map
  — and therefore every text→id resolution (this lane's kit sides, the
  altVendors lane, work-order part refs) — keys on the raw value, so a
  reference to a whitespace variant of such a PartID does not resolve.
  Not this lane's to change (shared resolution semantics); noted for
  the dedup-sweep/integrator backlog.
- **Owner decisions:** (a) the duplicate-pair rule if the shop's habit
  is known (RECOMMENDATION §1 — keep-first stands until then);
  (b) whether the FLUID/+1200 kit associations are worth recreating in
  ERRS by hand (the live rows cannot land as-is, CONFIRMED NOT FIXED);
  (c) the use_part column only alongside a WO-expansion build.
- **Dev-DB state:** shop 363 untouched (no retro-fill); `errs_db_2`
  schema unchanged (no migration needed — `part_kit_components` ships
  in the portable-v1 baseline). Scratch artifacts live under
  `~/.hermes/cache/scratch/opencode/fx-parts-kits/` (research-MDB copy
  + scratch store), safe to delete.