# FX-EMPLOYEE — employee legacy parity (queue item fx-employee-parity)

Agent lane: worker/fx-employee-parity, worktree /tmp/opencode/wt-fx-
employee-parity, branch base 84db5f4. Legacy evidence: the vm research
copy `~/git/autos2000/autosdata_20260129_044001.mdb` (jackcess 4.0.7
probe; snap20 corpus: 14 tblEmployees rows, 11 tblPRPayType rows),
plus the two captures `vm/shots/employee-list-legacy.png` and
`vm/shots/employee-detail-form-legacy.png` and the kb corpus control
names (txtPay, txtSupervisor, txtMiddlename, txtAddr1/txtAddr2,
txtCity/txtState/txtZip, txtHomePhone, txtOfficePhone; the Pay Type
combo source `~sq_cfrmEmployees~sq_ccboPayTypeID` = tblPRPayType
ordered by PayDesc).

The queue item's premise: the ERRS employees table carried only
employee_code/first/last/email/phone/hire/termination/active — every
other frmEmployees detail-form field and every Employee List column
was missing, and the pay_types master (migration 0022) had no import
source, so the Pay Type dropdown had nothing to show.

## CONFIRMED & FIXED

### 1. Legacy census established (MDB probe + captures)

- **tblEmployees**: 29 columns, 14 snap20 rows (E1–E13 + FUEL). The
  18 legacy-only fields the detail form carries: Middlename,
  Supervisor, Addr1/Addr2, City, State, Zip, HomePhone, SSNNo,
  BirthDate, LastReview, NextReview, EmergNotify, CurrentStatus,
  Comments, SexMale, Pay, PayTypeID (+ HireDate/TerminationDate which
  ERRS had but the generic mapping never carried).
- **tblPRPayType**: 12 columns, 11 rows — ids 15 Salary, 16 Hourly,
  18 Safety Bonus, 19 Advance on Pay, 22 PShare Admin Quarter,
  23 Business Exp. Reimb., 24 Hourly Overtime Pay, 27 Workman's Comp,
  30 Sales Commissions, 31 Piece-rate Pay, 32 Cash (ShortName NULL).
  All PayDesc values fit `pay_types.pay_desc VARCHAR(20)` and all
  ShortName values fit `short_name VARCHAR(8)` (max observed 20/8
  chars; verified against every snap20 row).

### 2. Migration 0024 — employee parity columns (commit `2c79482`)

`db/employee-parity-migration-0024.sql` (registered in
MigrationRunner): 18 ALTERs on `employees` — middle_name, supervisor,
address_line1/2, city, state, zip, home_phone, pay_type_id
`BIGINT SIGNED`, `pay DECIMAL(19,4)`, ssn, birth_date, last_review,
next_review, emerg_notify, current_status, comments TEXT, sex_male —
plus `fk_employee_pay_type` to pay_types. Effect probe
`SELECT supervisor FROM employees LIMIT 1`.

- `pay_type_id` is **signed** BIGINT to match `pay_types.pay_type_id`
  (MySQL errno 150 exact-type rule for FK endpoints).
- `db/portable-v1.sql` baseline carries the 18 columns **without** the
  FK: on the H2 profile pay_types is created by migration 0022 AFTER
  the baseline script, so the constraint exists only on the MySQL
  ALTER side.
- **Verified live**: errs_db_2 already carries all 18 columns +
  ledger row `0024_employee_parity` (migration applies immediately),
  while `pay_types` is still 0 rows — the importer does not
  retro-fill an existing shop (see HANDOFF).

### 3. AutosImport: tblPRPayType → pay_types + full tblEmployees carry (commit `2c79482`)

- Dedicated `payTypes(Database)` block, invoked **before** the TABLES
  loop (the seedPriceLevels precedent) so the employees case can
  resolve `pay_type_id` through the ids map. Rows land through
  `insertReturnKey` + `ids.put("pay_types", map)`; the map is
  registered even when the source table is absent so every MDB
  resolves the ref. `tblPRPayType` joins the dedicated exclusion set
  so the "retained only in source" sweep doesn't misreport it.
- `project() "employees"` case now carries hire_date,
  termination_date and every 0024 field: Middlename, Supervisor,
  Addr1/2, City/State/Zip, HomePhone, SSNNo, BirthDate, LastReview,
  NextReview, EmergNotify, CurrentStatus, Comments, SexMale, Pay,
  PayTypeID (resolved through the pay-type map; an unmapped id stays
  NULL, row still imports). SHORT_DATE_TIME columns go through
  `dateOrNull` (Jackcess hands back LocalDateTime; the time part is
  noise). `ck_employee_dates`-style inverted hire/term pairs stay in
  source instead of tripping the constraint mid-transaction (the
  canned-year rule); moot for the real corpus — all 14 rows have
  TerminationDate NULL (verified).
- **Dispositions** (row-level, per the fixture test):
  - blank EmployeeId row → stays in source (generic loop row-drop);
  - duplicate PayDesc pay type → stays in source (`uq_pay_type_desc`,
    the partAlts seen-set rule);
  - dangling PayTypeID → `pay_type_id` NULL, row still imports;
  - missing HireDate/Pay/SSN → NULL (never read as zero/empty).
- **RED-first fixture test** `AutosImportEmployeesParityTest`:
  jackcess MDB fixture (29-col tblEmployees rows E11/E3/blank-key/E99
  + tblPRPayType 16/31/32/dup-99, `addRowFromMap`, fixture rows
  deleted in `finally`), asserting 3 pay_types / 3 employees / 3
  external_record_links, the E11/E3/E99 field shapes above, and that
  the Pay Type combo source resolves ("Hourly" via id 16).

### 4. Employees UI — list grid, detail band, edit form (commit `a81727a`)

- **List grid** (legacy Employee List parity): name column now carries
  the middle initial ("JESSE A MCLEOD", employee-list-legacy.png);
  Supervisor, Address and City/State/Zip columns join in the legacy
  order. The name/CSZ expressions are dialect-safe on BOTH profiles
  (MySQL CONCAT NULL-propagates, H2 treats NULL as empty — a bare
  CONCAT would blank (MySQL) or double-space (H2) every row without a
  middlename); pinned by a new `H2GridSqlCompatTest` case that runs
  the module's own `listColumns()` SQL on H2. The general-search
  predicate reuses the same NAME_EXPR. SSN and birth date stay OFF
  the grid (PII — see below).
- **Detail page**: an "Employee Record" band carrying every 0024
  field; Pay rendered `formatDecimal` money (`$9.00`), Pay type via
  the resolved `pay_desc` LEFT JOIN.
- **Edit form**: all parity fields as inputs (theme classes only,
  `a2k-input`/`a2k-select`/`a2k-textarea`), pay-type select sourced
  from `payTypeOptions()` (the legacy combo order: pay_desc ORDER BY
  pay_desc), pay pre-filled as 2-decimal money.
- **Save path**: every text field edge-validated against its legacy
  column width (over-wide paste → 400 Validation, never a MySQL 1406
  as Invariant 500); dates normalized (QA-6/F9 family); unknown
  pay_type_id → 400 (`requireRef`), never a raw FK 500; insert and
  update carry the full 26-column field set (placeholder count pinned
  by the round-trip test).
- `EmployeesGridTest` extended: 8-column assertion + a new
  `parityFieldsRoundTripThroughFormGridAndDetail` case (save →
  detail head row → grid columns → width/dangling-pay-type 400s).
- **Verified on a private instance** (port 8092, `--experiment`,
  disposable): setup → skip import → save E11/E3 with parity fields →
  grid renders middle-initial name + Supervisor/Address/CSZ; created
  a pay type via the banking page → combo shows it → saved employee
  → detail shows "Pay type: Hourly" and "$9.00". No shared CSS
  touched; no grid sort/filter regressions (list-grid fragment
  untouched).

## CONFIRMED-NOT-FIXED (by design, documented in the 0024 header)

- **Left in source**: tblEmployees `SearchKey`, `EEOClass`,
  `Officephone/fax`, `Officephone/data`, `country` — ERRS carries one
  phone (mapped to legacy Office Phone), no EEO search key and no
  country field; these are report/legacy-form artifacts with no ERRS
  consumer.
- **tblPRPayType.OTPayTypeID / DefaultExpAcct** not reused: legacy id
  spaces ERRS cannot resolve (they point at legacy pay-type rows the
  import maps to fresh ids); `ot_enabled`/`ot_quantity`/`ot_rate` are
  carried, the pointer columns are not.
- No employee row drops for the legacy corpus: all 14 snap20 rows
  import (see the TASK step-3 disposition below).

## SUSPECTED

None. Every disposition above is pinned by a fixture assertion or a
verified DB state; no behavior rests on inference from the captures
alone.

## HANDOFF

- **The existing errs_db_2 shop is not retro-filled.** Migration 0024
  applied its schema immediately (verified: 18 columns + ledger row,
  `pay_types` = 0 rows), but importer changes only take effect on the
  next **Wipe & Import** — the owner's next import will carry the 14
  legacy employees and the 11 pay types. Pay types must land before
  or with employees (the importer guarantees this ordering
  internally); the owner can also maintain pay types by hand on the
  banking page meanwhile.
- `EmployeesService.payTypeOptions()` is the single combo source; any
  future payroll lane (time-entry rates, commission rules) should
  resolve employee pay through `employees.pay_type_id` → `pay_types`
  rather than the legacy PayTypeID space.
- If a future lane needs the Office Phone/fax split or EEO data, the
  0024 header lists the exact source columns.

## TASK step-3 disposition (missing employees)

Resolved — **no row drops for the legacy corpus**. The legacy research
copy carries exactly 14 employees (E1–E13 + FUEL) and all 14 are
linked in errs_db_2 (`external_record_links` entity 'employee' = 14).
The extra dev rows (236 total employees in errs_db_2) are ERRS-created
fixtures (FKE-* etc.), not import misses. No termination-date
violations exist (all TerminationDate NULL), so the inverted-hire/term
source-retention rule is defensive only.

## PRE-EXISTING FAILURES

None. Full suite under the test lock: **821/821 green** (baseline
818 + the three new tests: AutosImportEmployeesParityTest,
EmployeesGridTest.parityFieldsRoundTrip…, H2GridSqlCompatTest
.employeeGridNameAndCsz…).

## PII note

`ssn` and `birth_date` are **real legacy PII**. They are mapped and
imported for parity and rendered on the employee **detail page and
edit form only** — exactly the legacy frmEmployees detail-form
parity. They are deliberately absent from the list grid (no
grid-by-default display); the legacy Employee List capture confirms
the list never showed them either. Any future grid/report exposure of
these two fields is a new decision, not a carry-over.