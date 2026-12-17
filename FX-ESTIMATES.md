# FX-ESTIMATES — estimates import gap (queue item fx-import-estimates)

Agent lane: worker/fx-import-estimates, worktree /tmp/opencode/wt-fx-import-
estimates, branch base e929fca (the fx-import-canned-jobs +
fx-import-labor-types merge — this lane owns AutosImport.java exclusively;
the canned trio and labor-master mappings and the F10 conventions are
untouched). Jesse's report: the Open Estimates tab is empty — legacy
estimates were never imported. Verified at dispatch: AutosImport.java had
NO estimates mapping (its one "estimate" hit was estimated_hours on the WO
labor line) and shop 363 had 0 rows in `estimates` after the Dec 17 12:52
Wipe & Import. Jesse's captures: open-estimates-legacy.png (E189 UPS
Pensacola Gateway 7/10/2026 COMMANDER 30; E181 City Of Albany 7/1/2024;
E125 JAMES KNIGHT 4/15/2005 F-150) vs open-estimates-errs-fixtures.png
(empty grid). Root cause confirmed: the mappings never existed.

## CONFIRMED & FIXED

### 1. Legacy field lists established (MDB probe + kb/03 citations)

The queue item's "tblEstimates" guess is WRONG — no such table exists in
the MDB (jackcess 4.0.7 probe against
`~/git/autos2000/autosdata_20260129_044001.mdb`). Same for tblRTEstimate
(absent; its 9 corpus refs are string artifacts of the tblRT* report
temp-table family). The real family is the Quick-Estimate (QE) set:

- **tblQEstimate** (24 rows, kb/03:907): `EstimateID` TEXT key,
  `ECustomerID` LONG, `DateReceived`/`DateRequired` DateTime,
  `VehicleMilage`, `Problem` Memo, `NoWorkAmt`, `SalesTaxRate`/
  `SalesTaxRate2`, `LaborTaxRate1`/`LaborTaxRate2`, `Type` ('Estimate'
  constant), `Search`. **No status column** — verified against both the
  live MDB and kb/03.
- **tblQEstimateCustomers** (24 rows, 1:1 with the headers, keyed by
  ECustomerID): the frmQEDetail customer/vehicle snapshot
  (CompanyName/Contact*/Make/Model/Year/License) plus `SCustomerID`/
  `SVehicleID` — the form's own pointers into tblCustomers/tblVehicles.
  Probe: 19 of 24 SCustomerIDs resolve; the 5 that don't (ECust
  11/17/18/31/40) are walk-ins whose only copy is the snapshot (E125's
  customer 11 = JAMES KNIGHT per Jesse's capture; DateReceived
  2005-04-15 matches).
- **tblQEParts** (135 rows) / **tblQELabor** (29 rows): lines keyed by
  EstimateID; 49 of 135 part rows and 3 of 29 labor rows carry
  PartID/LaborTypeID = 'Est' (free-text, no master row). Price/LaborRate
  are never null in snap20; Problem is blank on all 24 headers.
- Legacy screen/query: frmQEDetail; qryQEOpenTickets feeds the Open
  Estimates list (kb/05-query-sql.sql:154); the totals band is
  sum(qty × price).
- **tblWOEstRev** (kb/03:1119) is a WORK-ORDER revision log keyed by
  WorkorderID (not EstimateID) — 1 shell row in snap20 (null
  WorkorderID, zero amounts). Out of scope; see HANDOFF.

### 2. Mappings written (AutosImport.java — exclusive lane, additive hunk)

A dedicated `estimates()` block called after `cannedLines()`. The
dedicated-tables set grew by the four QE tables only, so the final
"retained only in source" sweep no longer misreports them:

- **Header → estimates**: `estimate_number` = EstimateID verbatim;
  `customer_id` via the snapshot's SCustomerID → `ref("customers")`;
  `asset_id` via SVehicleID → `ref("assets")` (nullable); `status` =
  'draft' — the schema default, since the legacy carries no status (and
  the All Open Tickets grid filter is `status IN ('draft','sent')`,
  EstimateViewService.tickets); `problem` ← Problem; `created_at` ←
  DateReceived (the NOT NULL CURRENT_TIMESTAMP(6) default covers a
  missing date). An estimate whose customer does not resolve stays in
  source — the walk-in shape.
- **Lines → estimate_lines**: parts first, then labor, `line_number`
  numbered per estimate (legacy carries no line numbers;
  uq_est_line_number holds); `line_kind` 'part'/'labor'; `part_id`/
  `labor_code_id` via ref() — 'Est' free-text lands with a NULL FK and
  the description carries (the work_order_labor dangling-ref rule);
  `quantity` ← Quantity/EstTime; `unit_price` ← Price/LaborRate;
  `taxable` ← PartTaxable/LaborTaxable.
- **Skip rules**: quantity/time null or ≤ 0 stays in source (ck_est_line_
  qty quantity > 0 — the tblWOParts zero-skip rule, checked before the
  line counter so skips leave no gap); a null Price/LaborRate stays in
  source (unit_price NOT NULL — no fabricated zero; purely defensive,
  snap20 carries no null prices).
- **F10 guard**: case-folded seen-set on EstimateID — estimate_number is
  utf8mb4_unicode_ci (dev-DB probe) and uq_estimate_number
  (shop_id, estimate_number) would trip mid-transaction on a repeat
  (the laborTracks rule; the fixture pins it with a repeated E189).
- **Links**: header rows carry an external_record_links entry
  (entity_type 'estimate', external_table 'tblQEstimate') per the
  generic-loop convention; lines carry none (the canned-lines precedent).
- DateRequired deliberately stays out — a required-by date is not a
  validity date (`valid_until` means estimate validity; WOs take
  DateRequired as required_at). See CONFIRMED, NOT FIXED.

### 3. Regression test (red → green)

`AutosImportEstimatesTest` — fresh portable store (PortableStore.
initialize + MigrationRunner + AutosExchange.importSnapshot: the CLI
path, the AutosImportCannedJobsTest shape). Fixtures are created in-test
into a fresh @TempDir MDB (jackcess DatabaseBuilder.create) — no shared
MDB or dev-DB mutation, nothing to delete in finally, no ambient
assertions:

- E189 (the Jesse-capture shape: UPS + COMMANDER 30, resolved part/labor
  lines, an 'Est' free-text line, a zero-quantity and a zero-time line),
  E181 (City Of Albany), E125 (JAMES KNIGHT walk-in — snapshot-only
  customer, stays in source), a repeated E189 (F10 skip), E190 (dangling
  SCustomerID, stays in source).
- **RED**: `expected: <2> but was: <0>` (/tmp/red-est.log) — the
  zero-row gap. **GREEN** after the mapping (/tmp/green-est.log): 2
  estimates, 6 lines, the Open Estimates filter count 2, 2 links,
  per-line FK/numbering/price/taxable assertions, and the qryQETotals-
  band sum(qty × price) check.
- Fixture lesson: column types must match kb/03 (DateReceived
  SHORT_DATE_TIME, Price/LaborRate MONEY) — a TEXT-typed fixture made
  the importer's instanceof type checks skip the rows; that discipline
  is now pinned.

### 4. End-to-end verification on the real snap20 MDB

Scratch run of the importer against the research MDB on a throwaway H2
store (not committed — /tmp/snap-run.log):
`tblQEstimate: 19 mapped, 5 retained only in source` /
`tblQEParts/tblQELabor: 123 mapped, 41 retained only in source`;
estimates=19, estimate_lines=123, links=19. The retained 41 decompose
exactly (probe): 38 line rows under the 5 unresolved-customer headers
(33 parts, 5 labor) + 3 zero-quantity rows (1 part, 2 labor). All 19
land 'draft' with resolved customer + asset. E181's created_at
2024-07-01 matches Jesse's legacy capture. E189 (7/10/2026) postdates
snap20 (2026-01-29 export) — it lives in the owner's newer export; the
fixture reproduces its shape.

### 5. Grids fill on the owner's next Wipe & Import

Shop 363 was imported Dec 17 while the mappings were missing, so
estimates/estimate_lines are empty there. Importer changes never
retro-fill an existing shop (CONVENTIONS.md): **the Open Estimates grid
stays empty until the owner re-runs Wipe & Import** (owner-gated,
destructive — never run it for them). Expected result for snap20: 19
estimates (all draft, all with customer + asset), 123 lines.

### Commit

- `8665fea` fix(import): quick-estimate family mapping — tblQEstimate/
  tblQEstimateCustomers/tblQEParts/tblQELabor → estimates/
  estimate_lines (fx-import-estimates) — mapping + regression test, one
  commit.
- Report commit: see git log (FX-ESTIMATES.md).

## CONFIRMED, NOT FIXED

Schema gaps — HANDOFF, not a unilateral migration (MigrationRunner is
outside this lane's domain):

- **DateRequired**: no estimates column; deliberately not mapped to
  valid_until (required-by ≠ validity; WOs take it as required_at).
- **NoWorkAmt, SalesTaxRate/SalesTaxRate2, LaborTaxRate1/LaborTaxRate2,
  VehicleMilage, Type, Search**: no target columns on estimates /
  estimate_lines.
- **Line cost data**: tblQEParts carries Cost/CoreDep/HazWasteCharge/
  FET and tblQELabor a derived LaborTotal; estimate_lines has no
  unit_cost — margin data on imported estimates is lost (grid parity is
  unaffected: the totals band is qty × price).
- **Estimate revision history** (tblWOEstRev): no ERRS table; keyed by
  WorkorderID anyway, and a single shell row in snap20.
- **No schema migration**: estimates/estimate_lines already exist in
  errs_db_2 and portable-v1.sql; no MigrationRunner change needed or
  made.

## SUSPECTED

- Only the snap20 research copy is verifiable here. The owner's live
  export (the source of Jesse's E189 capture) may carry shapes snap20
  lacks; the mapping is structure-driven (kb/03 + the live-MDB column
  probe) and the trim + case-fold guards cover EstimateID
  whitespace/case variants not observed in snap20.
- Dev-DB noise: shop 363 currently shows 33 estimate rows — all ambient
  fixtures from the dev-profile test suite (sequential numbers
  "1"–"33", created 13:01–14:50 during today's test runs, zero tblQE%
  external_record_links). The dispatch-time state (0 rows after the
  Dec 17 12:52 import) stands as the gap evidence.

## HANDOFF

- **Owner-gated backfill**: the Open Estimates grid fills only on the
  owner's next Wipe & Import (never run it for them).
- **Schema-gap decisions** (owner/integrator): should estimates grow
  columns for the legacy tax rates / VehicleMilage / NoWorkAmt, and
  estimate_lines a unit_cost? Not needed for grid parity, but the legacy
  frmQEDetail displayed them. Recorded, not fixed unilaterally.
- **Status domain**: imported estimates are 'draft'; EstimateService's
  conversion guard (draft/sent → approved, idempotent) works on imported
  rows. No legacy-status wording applies — QE carries no status, so
  WoStatusLabels has nothing to render (unlike WOs).
- **H2GridSqlCompatTest**: not extended — the import SQL is INSERT-only
  through EngineDb (the canned precedent); no new shared SELECT
  fragment.
- **Audit lane coverage**: the dedup-sweep audit should confirm the QE
  family is covered; the four QE tables are dedicated (no generic-loop
  keys) and the header F10 guard is the seen-set (repeats skip; the
  legacy tables carry no unique keys of their own beyond EstimateID).
- Nothing else outside the domain list was touched; AutosImport.java
  hunks are additive (one import, one call-site line, one dedicated-set
  growth, one new method).