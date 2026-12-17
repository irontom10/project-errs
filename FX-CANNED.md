# FX-CANNED — canned jobs import gap (queue item fx-import-canned-jobs)

Agent lane: worker/fx-import-canned-jobs, worktree /tmp/opencode/wt-fx-import-canned-jobs.
Jesse's report: "canned jobs didnt get imported" (Dec 17). Verified at dispatch:
AutosImport had zero canned mappings; ERRS canned_jobs/canned_job_lines were
0 rows on shop 363. Root cause confirmed: the mappings never existed.

## CONFIRMED & FIXED

### 1. Legacy field lists established (MDB probe + kb/corpus citations)

Enumerated the trio from the VM research copy
(`~/git/autos2000/autosdata_20260129_044001.mdb`, jackcess 4.0.7) and
cross-checked against `kb/03-db-schema-raw.sql:147-185` — identical:

- **tblCanedHeader** (9 rows in snap20): `CanedID` LONG (key),
  `Desc` TEXT(50), `Name` TEXT(50), `Make` TEXT(50), `Model` TEXT(50),
  `EarlyYear` LONG, `LateYear` LONG. The legacy's own table name typo
  ("Caned") kept as-is; `row.get(name)` handles it.
- **tblCanedParts** (27 rows): `LineNo` LONG, `CanedID` LONG,
  `PartID` TEXT(50), `PartDescription` MEMO(255), `Quantity` DOUBLE,
  `Price` MONEY, `FET`/`CoreDep`/`CoreAveCost`/`HazWasteCharge` MONEY,
  `GroupID` TEXT, `PartTaxable`/`CoreTaxable`/`HazWasTaxable` BOOLEAN.
- **tblCanedLabor** (9 rows): `LineNo` LONG, `CanedID` LONG,
  `LaborTypeID` TEXT(50), `Description` MEMO(255), `EstTime` DOUBLE,
  `LaborType` TEXT (A–D price tier), `LaborRate` MONEY, `LaborTotal`
  MONEY, `LaborTaxable` BOOLEAN.

Corpus/UI evidence (kb/corpus/Autos2000-mde-str16.txt):

- frmCannedJobs hosts the two subforms keyed by CanedID
  (`~sq_cfrmCannedJobs~sq_cfrmCanedParts` :1608, :1686-1689; the
  subform filter `tblCanedParts.CanedID = [Forms]![frmCannedJobs]![txtCannedID]`, :3197).
- frmCanedLabor grid query (:9849 = kb/05-query-sql.sql:322):
  LineNo, CanedID, LaborTypeID, Description, EstTime, LaborType,
  LaborRate, LaborTotal, LaborTaxable — the labor line fields.
- frmCanedParts grid query (:10226 = kb/05-query-sql.sql:409):
  LineNo, CanedID, PartID, PartDescription, Quantity, Price, FET,
  CoreAveCost, CoreDep, HazWasteCharge, GroupID, PartTaxable,
  CoreTaxable, HazWasTaxable — the part line fields.
- Header list query (:39730 = kb/05-query-sql.sql:321) orders by
  `Name`; the frmCannedListSub labels pair "Quick Code" with
  `txtName` (:10079) — **the legacy "Quick Code" IS Name**.
- Add-form validation (:78097): "You must first enter a Description
  and a Name for this Canned Job" — Name is the required field
  (the table still carries a null-Desc row, snap20 job 60).
- Labor validation (:78132, :78143): hours required before a labor
  type, "You must have an Hourly Rate for this Labor Type".
- kb/03-db-schema.md:39 already predicted the mapping:
  tblCanedHeader/tblCanedLabor/tblCanedParts → canned_jobs /
  canned_job_lines.

**Line-kind split established:** tblCanedParts rows are part lines,
tblCanedLabor rows are labor lines (two subforms, two tables, one
CanedID parent). Price/qty/description fields: parts carry
Quantity/Price/PartDescription; labor carries EstTime (hours —
`CannedJobsService.copyToWorkOrder` feeds quantity to
`WorkOrderService.addLabor`'s hours parameter) /LaborRate/Description.
Legacy LaborTotal = EstTime × LaborRate reproduces exactly through
ERRS's `detail()` total band (qty × unit_price_override).

**LineNo data shape (probe):** one global sequence shared by BOTH
line tables (snap20: parts 42–69, labor 58–77 interleave across
jobs; zero (CanedID, LineNo) collisions; no zero/negative Quantity,
no null EstTime). It carries over verbatim — the legacy grid showed
LineNo (txtLineNo), and uq_canned_job_line holds.

**Year data shape (probe):** 3 of 9 headers carry EarlyYear=0/
LateYear=0 (legacy's "no year" marker); none inverted.

### 2. Mappings written (AutosImport.java — exclusive lane)

- **tblCanedHeader → canned_jobs** via the generic TABLES loop
  (single AUTO_INCREMENT key): editable columns description←Desc,
  name←Name, manufacturer←Make, model←Model; `project()` adds
  code←CanedID verbatim (the labor_codes.code rule; grids search
  code OR name), year_from/year_to via a 1..9999 guard (0/negative/
  null stay unset — the laborPrices zero-tier rule; an inverted
  range keeps the row in source rather than tripping
  ck_canned_job_year mid-transaction), active=TRUE (the labor_codes
  rule). Blank Name keeps the row in source (NOT NULL; corpus:78097).
  external_record_links entity `canned_job` per landed row.
- **tblCanedParts/tblCanedLabor → canned_job_lines** via a dedicated
  `cannedLines()` block (F10 seen-set): two source tables share one
  target unique key (canned_job_id, line_number), so the generic
  loop's per-table duplicate guard does not suffice — the seen-set
  on `job+NUL+LineNo` skips exact repeats and also covers a
  per-job LineNo convention where the two tables could collide.
  Part lines: line_kind 'part', part_id←ref(parts, PartID) (dangling
  stays NULL, the work_order_parts rule), description←PartDescription
  (null coalesces to '' — NOT NULL), quantity←Quantity,
  unit_price_override←Price. Labor lines: line_kind 'labor',
  labor_code_id←ref(labor_codes, LaborTypeID) (dangling NULL, the
  tblWOLabor rule), description←Description, quantity←EstTime,
  unit_price_override←LaborRate. Quantity ≤ 0 or null keeps the row
  in source (ck_canned_job_line_qty; the tblWOParts zero-skip rule).
  Rows without a mapped header stay in source. No
  external_record_links (the part_groups/part_aliases/labor_track_
  types precedent).
- Both tables added to the dedicated exclusion set so the summary
  does not double-count them.

Hunk discipline: the merged tblLaborTypes/tblLaborTrackTypes mappings
(LaborRateA–D tiers) and the F10 dedup conventions are untouched —
the diff only adds. No forbidden file touched; no migration added
(schema already exists in errs_db_2 and portable-v1.sql).

### 3. Regression test (red → green)

`src/test/java/net/errs/portable/AutosImportCannedJobsTest.java` —
runs the real CLI importer (AutosExchange.importSnapshot) against a
fresh portable store (the AutosImportLaborTypesTest pattern; jackcess
fixtures in-test, addRowFromMap for the wide tables).

RED (pre-mapping): `expected: <3> but was: <0>` canned_jobs — zero
rows, the reported gap. GREEN (post-mapping), fixture rows pin:

- header lands with code←CanedID, name/manufacturer/model carry,
  null years stay null, legacy zero years stay unset, null Desc stays
  null, active=TRUE; blank-Name and inverted-year headers stay in
  source; one external_record_link per landed header;
- part lines: legacy LineNo verbatim, PartID resolves to the part,
  dangling PartID → NULL part_id (exactly one), null description →
  '', Price → unit_price_override; zero-quantity line stays in source;
  exact repeat skipped by the F10 seen-set;
- labor lines: LaborTypeID resolves through labor_codes, dangling →
  NULL (exactly one), EstTime → quantity, LaborRate → override;
  zero-EstTime stays in source; exact repeat skipped; cross-table
  LineNo collision with a part line skipped (uq_canned_job_line
  guard); orphan-job lines stay in source;
- the frmCannedTotals band reproduces: SUM(quantity ×
  unit_price_override) = the six legacy line totals.

Suite result: **814/814 pass** under
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test` (second run). The
first run showed one failure — EngineReportsArMktFixTest
.customerListOneRowPerCustomer (shared-DB fixture contention,
unrelated: random-suffix customers on the shared disposable DB); it
passed in isolation and on the re-run. Pre-existing, not caused by
this lane.

### 4. End-to-end verification on the real snap20 MDB

Ran the real importer against
`~/git/autos2000/autosdata_20260129_044001.mdb` (throwaway portable
store): **9 canned_jobs, 36 canned_job_lines (27 part + 9 labor),
0 null part/labor refs, 9 links** — every legacy row lands (no
zero-qty/zero-hours/collision rows exist in the corpus). Per-job
line counts match the probe exactly (55→8, 57→7, 58→7, 59→5,
60→6, 45/50/53→1 each). Job 56 ("161991B") has 0 lines in the legacy
data itself — a legacy data fact, not an import gap.

### 5. Grids fill on the owner's next Wipe & Import

Shop 363 was imported Dec 17 while the mappings were missing, so
canned_jobs/canned_job_lines are empty there. Importer changes never
retro-fill an existing shop (CONVENTIONS.md): **the canned grids stay
empty until the owner re-runs Wipe & Import** (owner-gated,
destructive — never run it for them).

### Commit

- `a9485e6` fix(import): canned jobs trio mapping — tblCanedHeader →
  canned_jobs, tblCanedParts/tblCanedLabor → canned_job_lines
  (fx-import-canned-jobs) — mapping + regression test, one commit.
- Report commit: see git log (FX-CANNED.md).

## CONFIRMED, NOT FIXED

- **Line-level legacy fields the ERRS line schema does not carry**:
  tblCanedParts FET/CoreDep/CoreAveCost/HazWasteCharge/GroupID and
  the three taxable flags; tblCanedLabor LaborType (the A–D tier
  selector) and LaborTaxable. canned_job_lines has only
  part_id/labor_code_id/description/quantity/unit_price_override —
  these legacy columns have no target and stay in source. This is a
  schema gap, not an import defect; the tier choice is already baked
  into LaborRate at canning time. Product decision → HANDOFF.
- **ERRS line_kind superset**: ck_canned_job_line_kind allows
  'sublet'/'fee'; the legacy canned trio has no sublet/fee rows
  (legacy sublets live in tblWOSublet, a WO table). Nothing to map.
- **No schema migration**: canned_jobs/canned_job_lines already exist
  in errs_db_2 (0 rows) and portable-v1.sql; no MigrationRunner change
  needed or made.

## SUSPECTED

- **LineNo global-sequence convention**: inferred from snap20 data
  only (parts 42–69 and labor 58–77 interleave; zero collisions).
  The VBA counter that assigns it was not located in the corpus. If
  a future MDB numbers lines per-job instead, the F10 seen-set still
  keeps the import safe, but a parts/labor collision on one line
  number would drop the second row (bounded, reported in the
  retained-in-source count). Confirming would need the frmCannedJobs
  VBA source (not in the research copy).
- **EarlyYear/LateYear 0 = "no year"**: inferred from the data (3 of
  9 headers carry 0/0; the legacy UI binds txtEarlyYear/txtLateYear
  with no explicit zero handling in the corpus). Treating 0 as unset
  mirrors the laborPrices zero-tier rule; carrying 0 literally would
  show year 0 in the grids. If the owner prefers verbatim zeros, the
  yearOrNull guard is the single point to change.

## HANDOFF

- **Schema gap decision** (owner/integrator): should canned_job_lines
  grow the legacy charge/flag columns (FET, CoreDep, CoreAveCost,
  HazWasteCharge, PartTaxable/CoreTaxable/HazWasTaxable, LaborTaxable)
  so a canned copy to a WO could carry them (copyToWorkOrder currently
  passes nulls for the charge columns)? Not needed for parity of the
  grids — frmCannedTotals only sums qty × price — but the legacy
  subforms displayed them. Recorded, not fixed unilaterally.
- **Audit lane coverage**: the fx-import-dedup-sweep audit should
  confirm the canned trio is now covered; the two line tables are
  F10-guarded via the seen-set (no SELECT-existing guard needed —
  repeats skip, and the legacy tables carry no unique keys of their
  own beyond LineNo).
- **H2GridSqlCompatTest**: not extended — the canned SQL is
  INSERT-only through EngineDb (portable-compatible, proven by the
  fixture test running on the PortableStore H2 dialect); no new
  shared SELECT fragment was introduced.
- **Shop 363**: grids fill only on the owner's next Wipe & Import
  (owner-gated, destructive). Expected result for snap20: 9 canned
  jobs, 36 lines (verified end-to-end above).
- Nothing else outside the domain list was touched; AutosImport.java
  hunk-split at merge is clean (additive hunks only).