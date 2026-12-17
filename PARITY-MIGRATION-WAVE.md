# PARITY-MIGRATION-WAVE — 0023 commission/alt migration + frmCOMPartsLabor / frmCustomerAltSub surfaces

Wave closing the two migration-blocked HANDOFFs recorded in
`PARITY-CUSTOMER-DIALOGS.md` (§ HANDOFF / EXTERNAL-BLOCKED):

1. **frmCOMPartsLabor** — employee commission parts/labor summary
   (blocked: no `lcomp`/`lcomp_date`/`pcomp`/`pcomp_date` columns).
2. **frmCustomerAltSub** — alternate-customer variant (blocked:
   `tblCustomersAlt` excluded from import scope; no hosting table).

Ownership observed: migration `0023_commission_alt` (exclusive 0023+
this wave, re-checked MigrationRunner at fire time — 0022 banking was
the newest entry when this lane started); all code confined to owned
surfaces (`internal/labor/**`, `internal/customer/**`,
`net/errs/portable` migration/import). No touches to workorder detail
surfaces, banking, inspection, system, reports print infra, shared
chrome, a2k.css (untouched entirely), or build files.

## Commits (each a verified increment; locked suite green at the end)

| Hash | Increment |
|---|---|
| `48ed2c0` | `feat(db): migration 0023 — commission flags (lcomp/pcomp) + customer_alts` |
| `051acd0` | `feat(import): map 0023 columns + tblCustomersAlt through AutosImport` |
| `e4064ca` | `feat(labor,customer): frmCOMPartsLabor commission summary + frmCustomerAltSub variant` |

Nothing pushed. Branch `worker/parity-migration-wave`.

## Migration 0023 — schema and legacy mapping

File: `src/main/resources/db/commission-alt-migration-0023.sql`,
registered in `net/errs/portable/MigrationRunner.java` with EFFECT
PROBE `SELECT lcomp FROM work_order_labor LIMIT 1` (column existence,
never COUNT over empty table — banking-lane pattern):

- `work_order_labor`: `lcomp` (BOOLEAN NOT NULL DEFAULT FALSE),
  `lcomp_date` (DATETIME NULL) — legacy `tblWOLabor.LComp`/`LCompDate`.
- `work_order_parts`: `pcomp` (BOOLEAN NOT NULL DEFAULT FALSE),
  `pcomp_date` (DATETIME NULL), `employee_id` (BIGINT UNSIGNED NULL,
  FK-style ref to employees) — legacy `tblWOParts.PComp`/`PCompDate`/
  `EmployeeID`.
- New table `customer_alts` (`alt_id` PK auto-inc, `customer_id` FK →
  customers, `vehicle_id`, `company_name`, `contact_first_name`,
  `contact_last_name`, `phone_number`, timestamps) — legacy
  `tblCustomersAlt`. Follows the `customer_contacts` child pattern
  (FK to customers, no shop_id — children inherit shop scope through
  the parent customer).

Schema decisions:

- **FK columns are BIGINT UNSIGNED**: legacy raw-schema keys are
  unsigned; MariaDB rejected the signed FK with errno 150 otherwise.
  H2 MODE=MySQL accepts UNSIGNED, so the single file serves both.
- **`lcomp`/`pcomp` as BOOLEAN NOT NULL DEFAULT FALSE** per the
  HANDOFF sketch; backfill is implicit (existing rows read FALSE,
  NULL dates).
- **`customer_alts` chosen over a customers-column mapping**: the
  legacy form is a per-customer datasheet (qryCustomersAltCustomer),
  2 rows in snap20 for customers 1396/1410; a child table preserves
  multiplicity and matches the existing contacts/addresses pattern.

## Convergence evidence — BOTH profiles

- **Portable H2 (MODE=MySQL, DATABASE_TO_LOWER)**:
  `MigrationRunnerTest.commissionAltConverges` — red on base
  (columns absent), green post-0023; whole class 15/15.
  `H2GridSqlCompatTest` 8/8, including
  `commissionAltMigrationSqlExecutesOnH2` (the REAL migration file
  executes on H2) and `commissionSummarySqlExecutesOnH2` (the REAL
  `LaborService.commissionSummarySql` fragment — not a mirror —
  executes on the H2 dialect: UNION ALL aggregation, COALESCE eid
  sentinel join, day-inclusive Between binds, `(unattributed)` row).
  `EnginePortableTest` 9/9 (full portable baseline boots on 0023).
  `db/portable-v1.sql` mirrors all 0023 effects (runner records 0023
  without re-running — the 0017 pattern).
- **MySQL errs_db_2 (dev profile, docker errs-engine-db:33080)**:
  hand-converged and re-verified at report time:
  `schema_migrations` contains `0023_commission_alt`;
  `work_order_labor.lcomp tinyint(1) NOT NULL DEFAULT 0`,
  `lcomp_date datetime(6) NULL`; `work_order_parts.pcomp`/`pcomp_date`
  + `employee_id bigint(20) unsigned`; `customer_alts` present with
  the full column set above.

## Import mapping (commit 051acd0)

`net/errs/portable/AutosImport` now maps:

- `tblWOLabor.LComp`/`LCompDate` → `lcomp`/`lcomp_date`.
- `tblWOParts.PComp`/`PCompDate` → `pcomp`/`pcomp_date`;
  line-level `EmployeeID` → `employee_id` resolved through the
  employees mapping (legacy EmployeeID is TEXT(50), not an id).
- `tblCustomersAlt` → `customer_alts`; orphan rows stay in source;
  `external_record_links` entity_type `customer_alt`.

Test: `AutosImportCommissionAltTest` (1/1) — red on base
(`LComp=true imports as lcomp expected true but was false`), drives
the real `AutosExchange --import-mdb` over a Jackcess-built MDB.
Jackcess gotchas handled: V2000 rejects EXT_DATE_TIME (use
SHORT_DATE_TIME); `Table.addRow` returns Row; imported
customer/employee ids are local (resolved via mapping).

snap20 census (read-only MDB, coordinator-owned legacy VM not
driven): tblWOLabor 19688 rows / 0 LComp; tblWOParts 35674 / 1 PComp
(WorkOrderPartID 25020, 2007-05-07, no EmployeeID); tblCustomersAlt 2
rows. Empty-state + fixture-only proof is the only option for labor
commissions; the unattributed-parts case is exercised by fixtures
because the one real PComp row has no EmployeeID.

## Domain decisions (evidence from corpus only)

Legacy semantics confirmed from `~/git/autos2000/kb` (read-only):

- `qryEmpComLabor` (kb/05-query-sql.sql:433): filters
  `LComp=-1 AND LCompDate Between txtEmpSumFrom And txtEmpSumTo`;
  totals `LaborTotal` = round HALF-UP(LaborRate × EstTime, 2)
  (kb/08 §2.2).
- `qryEmpComParts` (:434): filters `PComp=-1` **only — no date
  predicate**; totals currencytozero(Price × Quantity). Parts
  commissions therefore span ALL periods; documented on the page and
  proven by tests (an out-of-window PComp line still counts).
- Attribution is line-level `EmployeeID` on both tables; the legacy
  RIGHT JOIN keeps blank-employee rows — reproduced as the
  `(unattributed)` row (employeeId null, sorts last), because
  snap20's only PComp row carries none.
- Between window is day-inclusive: `>= from 00:00` and
  `< to+1day 00:00`; a null bound widens that side.
- Money is engine-computed only (`LaborService.commissionSummary`,
  per-line `ROUND(...,2)` then SUM); the template renders numbers,
  never does math.
- Shop isolation: `work_order_labor`/`work_order_parts` are unscoped,
  so every commissioned line must hang off a work order of THIS shop
  via `EXISTS (SELECT 1 FROM work_orders wo WHERE wo.work_order_id =
  wl.work_order_id AND wo.shop_id = ?)` — the EMPLOYEE_STATS pattern.
- Employee filter (`cboEmpSum`) narrows to one employee; the
  `eid=0` sentinel for unattributed lines never matches a real id.

## Per-form disposition

### frmCOMPartsLabor — IMPLEMENTED (HANDOFF closed)

`/labor/commissions` (new, `internal/labor`): employee commission
summary over the 0023 columns. Legacy filter row preserved: `cboEmpSum`
employee select (All + per-employee) + `txtEmpSumFrom`/`txtEmpSumTo`
Between inputs. Grid: Employee / Code / Labor Lines / Labor
Commission / Parts Lines / Parts Commission / Total, plus a Totals
footer row (rptCOMLabor / rptCOMPart footers, corpus 40179-40350).
Empty state: "No commissioned lines for this window." Nav: Labor menu
gains **Employee Commissions** (`LaborNavContributor`); the stale
"Commission tracking is not part of errs_db_2_0." note in
`employees.html` is superseded with a link to the new surface.

### frmCustomerAltSub — IMPLEMENTED (HANDOFF closed)

Customer detail (`/customers/{id}`) gains the **Alternate Contacts**
section from `customer_alts` (legacy qryCustomersAltCustomer
datasheet: alt CompanyName, Name = ContactFirstName & " " &
ContactLastName, PhoneNumber; `CustomerService.alts(id)`). Empty
state: "No alternate contacts." The import-scope decision the HANDOFF
asked for: `tblCustomersAlt` IS now in import scope (0023 table,
mapped in AutosImport) — kb/13:116's exclusion is superseded by this
wave.

## Tests (red-green per feature; totals)

New, all red on base first (compile-failure red: `cannot find symbol
method alts(long)` / `commissionSummary(...)`; runtime red for the
import test):

- `LaborCommissionSummaryTest` (3): window totals, parts-span,
  HALF-UP rounding proof (0.125 × 1.00 → 0.13), unattributed row,
  shop isolation (other shop's commissioned lines invisible),
  employee filter, empty state. TestEnv fixtures on disposable
  MySQL, `@AfterEach` residue proof.
- `CustomerAltSurfaceTest` (2): legacy shape (name concat, company
  "" when null, nullable vehicleId) + empty state.
- `LaborCommissionPageTest` (2) / `CustomerAltDetailPageTest` (2):
  rendered pages; engine-computed money in HTML; Between window
  excludes labor but not parts; "Alternate Company" / "No alternate
  contacts." states.
- `MigrationRunnerTest.commissionAltConverges`,
  `H2GridSqlCompatTest.commissionAltMigrationSqlExecutesOnH2` +
  `.commissionSummarySqlExecutesOnH2`,
  `AutosImportCommissionAltTest` — migration/import convergence
  (both profiles, above).

Regression: touched packages (Labor\*, Customer\*, Autos\*, Engine\*,
Migration\*, H2\*, DataUtility\*) 340/340 before commit.

## Locked-suite evidence

`set -o pipefail; flock -w 7200 /tmp/errs-tests.lock ./mvnw test`
→ `logs-wave-suite.log`: **Tests run: 720, Failures: 0, Errors: 0,
Skipped: 0 — BUILD SUCCESS, exit 0**. The prior-lane known flake
(`EngineApTest.billAndPaymentHappyPath`, unmerged fix on
worker/parity-print 4db6c8b) did not recur.

## Browser inventory (Playwright/Chromium headless, 127.0.0.1:8101)

Private dev instance (dev profile = MySQL errs_db_2 shop 363,
loopback-only per DevSecurityConfig). Fixture wrapper
`errs-browser-parity-wave.sh` plants PW- markers (employee, work
order + 3 commissioned lines, alt contact, owner user), runs
`errs-browser-parity-wave.mjs`, cleans up, proves zero residue.

- `parity-wave-results.json` — **21/21 PASS**: sign-in; commission
  page title/fixture rows/engine-computed totals (160.00 = 2.00×80.00,
  19.00 = 2×9.50, unattributed 72.77, Totals footer 91.77); legacy
  filter row (employee + LCompDate Between); nav item; Between window
  drops out-of-window labor while parts span; `cboEmpSum` narrows to
  one employee; customer-detail Alternate Contacts section (company,
  name concat, phone); employees.html note supersession; zero
  pageerror/console errors; only the baseline favicon 404 in network.
- Screenshots: `wave-commissions.png`, `wave-commissions-window.png`,
  `wave-commissions-filter.png`, `wave-customer-alt.png`
  (all under `~/.hermes/cache/scratch/opencode/`).

## Cleanup proof

- Fixture residue after probe: work_orders PW- = 0, employees PW- = 0,
  customer_alts PW- = 0, shop_users PW- = 0 (wrapper prints all four).
- Dev instance on 8101 stopped before this report; 8090/8091 main and
  8092-8099 prior lanes untouched (verified via `ss -ltn` before and
  after; 8100/8102 sibling lanes never touched).
- No runtime DDL outside the migration; errs_db_2 schema changes are
  exactly the 0023 effects listed above.

## Unresolved live questions (for a coordinator VM pass)

- `txtEmpSumFrom`/`txtEmpSumTo` default values when the legacy form
  opens (today? last closed period?) — not recoverable from the
  read-only corpus; the page defaults both to empty (= open window),
  which the tests pin.
- Whether legacy `cboEmpSum` listed only active employees; the page
  lists all (employees table has no active filter on the labor
  surface). snap20 census cannot answer.