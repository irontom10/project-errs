# QA-OPS — shared list grid contract verification (QA-1)

Independent QA pass over the 16 ported list pages against
`docs/shared-list-grid.md`, plus the customer-scoped vehicles variant and
the `/workorders?tab=counter` board. Read-only verification: HTTP probes
over a running dev instance cross-checked against MariaDB. No code,
template, config or test was modified; this report is the only repo file
added by the QA branch.

- Instance: worktree @ `642e354` (merge of `worker/lists-office`), branch
  `worker/qa-ops`; dev profile on port **8091** with `errs.shop-id=363`
  (CSRF disabled, anonymous permitted — DEPLOYMENT.md §4).
- Database: MariaDB 11.8.10, `errs_db_2` @ 127.0.0.1:33080 (read-only SQL
  cross-checks; the shop-363 data is stable under concurrent test writes).
- Harness (outside the repo, `/tmp/qa-ops/`): `gridprobe.py` (P1–P9 probe
  matrix + JSONL recorder), `pagecfg.py` (17 page configs — predicates,
  column expressions, tie breakers and default sorts mirrored from the
  service source at 642e354), `counterprobe.py` (counter tab + open-board
  scope), `aggregate.py` (verdict roll-up). Evidence: `probes.jsonl` /
  `probes.log`, 561 records.
- Result: **541 PASS / 17 SKIP / 3 NOTE / 0 FAIL** across 17 page configs.
  App log: 0 ERROR lines; every WARN is an expected Validation-400
  resolution from the P4/P9 hostile-range probes.

## VERDICTS

Probe counts include the baseline-total and summary records per page;
SKIP = documented dataset gap (see COVERAGE), NOTE = observation outside
the grid (see FAILURES & OBSERVATIONS).

| # | Page | Route | Probes | Verdict | Notes |
|---|------|-------|--------|---------|-------|
| 1 | parts categories | `/parts/categories` | 34 | PASS | Global catalog table (no `shop_id` column); concurrent-suite fixture rows (`TESTC%`, `Grid Cat%`) visible in the shared test DB. `parent` column empty dataset-wide → filter probe skipped. No number/date columns → P4 N/A. |
| 2 | parts groups | `/parts/groups` | 29 | PASS | Clean; shop-scoped (74 rows). |
| 3 | parts usage | `/parts/usage` | 28 | PASS | Legacy cascade preserved: list requires the `make` param (probed with the most common shop-363 make, *International*, 386 rows); without it the page renders the "Select a make" state. No number/date columns → P4 N/A. |
| 4 | labor tracks | `/labor/tracks` | 25 | PASS | "Track ID" label is a business key (whitelisted per LISTS-OPS.md + the identifier rule); generated `Search Track ID` aria/placeholder unwrapped before the whitelist check. P4 N/A. |
| 5 | labor employees | `/labor/employees` | 31 | PASS | P8 per-employee rate stats verified for 12 rows keyed on the unique TESTEMP business code. Concurrent suite left 10+ same-name "Appt Test" fixture employees — name-based lookups are ambiguous; harness keys on `employee_code`. |
| 6 | labor prices | `/labor/prices` | 29 | PASS | P8 per-row rates (25 rows); scoped total 231 vs 272 unscoped join count. |
| 7 | labor type search | `/labor` | 31 | PASS | Legacy "Labor Type ID" label kept on the business `code` field (whitelisted). |
| 8 | employees | `/employees` | 30 | PASS | Status scope: 768 of 778 employees rendered, SQL-verified. `phone` column empty dataset-wide → filter probe skipped. |
| 9 | appointments | `/appointments` | 36 | PASS | Shop scope 43 vs 1109 unscoped (other-shop excluded). `vehicle` (all 1109 rows asset-less) and `notes` (0 non-empty) columns empty → filter probes skipped. NOTE: legacy `frmAppEmpSch` employee select (page form, outside the grid). |
| 10 | inventory low | `/inventory/low` | 30 | PASS | Clean; derived `STOCK_BALANCE` sort expression sequence-verified. |
| 11 | inventory history | `/inventory/history` | 37 | PASS | P8 per-row unit costs (12 rows); scope 287 vs 3261 unscoped movements. `WO #` column empty for shop-363 movements (0 WO-linked) → filter probe skipped. |
| 12 | inventory on-order | `/inventory/on-order` | 31 | PASS | P8 per-row on-hand (15 rows); derived on-order base table scope-verified. Range column has no non-null values → P4-valid skipped. |
| 13 | purchasing | `/purchasing` | 31 | PASS | P8 per-line totals (25 rows); scope 403 vs 2808 unscoped POs; open/received/closed bucket filters preserved. |
| 14 | vehicles | `/vehicles` | 31 | PASS | Unit column renders a VIN fallback when the unit number is empty (legacy template) — sort/filter cross-checked against the display expression over the full 3315-row page. NOTE: Add Vehicle form "Owner customer ID" FK input (page form, outside the grid). |
| 15 | customer vehicles | `/customers/547/vehicles` | 27 | PASS | Ownership-link scope (186 rows, valid/current links only). P4 N/A; same Add Vehicle NOTE as #14 (input pre-filled with the scoped customer id). |
| 16 | closed work orders | `/workorders/closed` | 41 | PASS | P9 legacy params: `from`/`to` date validation (400 "Dates must use YYYY-MM-DD"), end-inclusive `to` (+1 day), `paid`/`unpaid` EXISTS cross-check (paid html=sql=14557). P8 per-row totals (15 rows, ON_GROSS per `errs.tax.policy`). 4950 other-shop WOs excluded. |
| 17 | open tickets board | `/workorders` | 33 | PASS | Scope 278 = 278 shop-363 open/in-progress/waiting WOs (4950 other-shop excluded by construction); `number:desc` ledger default verified. |
| 18 | counter tab | `/workorders?tab=counter` | 27 | PASS | OC counter fixture churns under the concurrent self-cleaning suite (present at P1, absent at baseline, present again at P5): empty-state markup, default sort, pagination and hostile inputs verified against the empty state; filter probes skipped on the empty page. 5-column counter column set verified (no Model column). |

## FAILURES & OBSERVATIONS

**No contract failures.** Every P1–P9 probe that the dataset could
exercise passed; the 17 SKIPs are dataset gaps (enumerated in COVERAGE)
and the 3 NOTEs are page-level observations outside the grid:

1. **Vehicles Add Vehicle form — "Owner customer ID"** (low, informational).
   Repro: `curl -s 'http://127.0.0.1:8091/vehicles' | grep 'Owner customer ID'`
   — a `<label>` plus numeric `customerId` input in the page-level Add
   Vehicle form (also on `/customers/{id}/vehicles`, pre-filled with the
   scoped cid). The identifier rule says PKs must not appear as "editable
   user inputs"; this is a legacy write-path form (FK selection requires
   the customer key) outside the list grid, whose own headers/filters/pager
   are clean (P7 grid-scope PASS on both routes).
2. **Appointments legacy schedule filter** (informational).
   Repro: `curl -s 'http://127.0.0.1:8091/appointments' | grep -A2 'name="employeeId"'`
   — the collapsible `frmAppEmpSch` parity block has an Employee select
   whose option *values* are employee ids with name display text. Standard
   FK-select pattern (ids in form values, names displayed); outside the
   grid; the grid's own employee filter is a name text filter.
3. **Vehicles unit display fallback** (informational, legacy parity).
   `vehicle/list.html` renders `#strings.isEmpty(r.unit) ? r.vin : r.unit`
   while sorting and filtering use `COALESCE(a.unit_number, '')`. The
   811 empty-unit assets display their VIN; the full-page sequence was
   verified against the display expression in sort order (500-row
   cross-check, PASS). Display-vs-sort divergence is inherent to the
   template, not a grid contract break.
4. **Global reference tables** (informational). `customers`, `assets`,
   `employees`, `labor_codes` and `part_categories` carry no `shop_id`
   column in `errs_db_2` — shop scoping applies to the transactional
   reads (WOs, POs, movements, appointments, price levels, part usage),
   all verified. Catalog lists are global by schema; concurrent-suite
   fixtures are visible in the shared test DB but do not affect
   shop-363-scoped pages.

## METHOD

- **Launch**: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
  -Dspring-boot.run.arguments="--server.port=8091"` detached from the
  worktree; stdout/log kept at `/tmp/qa-ops/app-8091.log`. No login
  needed: dev profile disables CSRF and permits anonymous access
  (DEPLOYMENT.md §4); confirmed unauthenticated 200 + grid markup.
- **Probe matrix per page** (docs/shared-list-grid.md):
  - P1 baseline markup — `errs-grid-sort` buttons, `errs-list-controls`,
    pager with Last, `data-live-list` form, `errs-list-body` tbody,
    retained hidden `sort` input, column labels/order vs the service
    column set, one filter input per column kind, default sort.
  - P2 sort — every service-declared sortable column asc + desc (72
    direction probes): strict sequence cross-check against SQL
    `ORDER BY <expr> <dir>, <tie>` (25-row page, one full-size retry on
    mismatch); number/date columns additionally checked for rendered
    monotonicity and null placement; vehicles `unit` compared against the
    template's display expression.
  - P3 filters — per text column: subset check on the rendered page,
    filter-value retention, and for the designated column a SQL LIKE
    cross-check using the grid's own escaped predicate (`ESCAPE '!'`,
    `!`/`%`/`_` escaped per ListGrid.filters).
  - P4 ranges — min>max → 400 with the exact Validation message
    ("minimum exceeds maximum" / "start exceeds end"); valid ranges
    inclusive; date ranges end-inclusive via `< DATE_ADD(?, INTERVAL 1
    DAY)`; single-day ranges verified; invalid number/date → 400.
  - P5 pagination — `page=2&size=10` → 200 with ≤10 rows; exact row
    totals derived via size=500 first+last page counting and compared to
    SQL COUNT under the shared baseline predicate (18/18 pages equal);
    page/size clamping (`ListGrid.size` caps [1,500], page floor) and
    400 shapes for non-numeric page/size and unknown sort keys.
  - P6 hostile input — `' OR 1=1--`, `<script>alert(1)</script>`, `%`,
    `!`, `_` per page: never 500, no SQL error text, raw payload absent,
    escaped reflection present, injection row-set equal to the escaped
    LIKE count, wildcard-escape contract verified.
  - P7 identifiers — grid-scope scan of headers, aria-labels,
    placeholders, labels and `f_*` field names for PK-like text;
    business-key whitelist ("Labor Type ID", "Track ID"); page-level
    form findings recorded separately as NOTEs.
  - P8 scope + financials — per-page SQL: scoped vs unscoped counts and
    per-row value checks (WO totals ON_GROSS, PO line totals, movement
    unit costs, on-hand, employee rate stats, price rates).
  - P9 legacy params (closed WOs) — `from`/`to` parsing and 400 shape,
    end-inclusive `to`, `paid`/`unpaid` latest-invoice allocation
    EXISTS cross-check (paid html=sql=14557).
- **Cross-check fidelity**: predicates, column expressions, tie
  breakers (including the direction-embedded `"w.work_order_id DESC"`)
  and controller-injected ledger defaults (`number:desc`,
  `occurredAt:desc`, `startsAt:desc`) were copied from the service
  source at 642e354 into `pagecfg.py`; SQL runs through the mariadb CLI
  (`--batch --raw`) with empty-string values preserved in parsing.
- **Concurrency**: a parallel QA instance (qa-office, ports 8092/8093)
  shares `errs_db_2`; its suites write random shops (shop 363 stable)
  with self-cleaning fixtures (6b10867). Observed effects: counter-tab OC
  fixture churn, "Appt Test" employee fixtures, `TESTC%`/`Grid Cat%`
  category fixtures in the global catalog. The harness retries a
  mismatching probe once; no persistent deltas remained and no MATERIAL
  findings were recorded. Scope discrimination evidence: 2808 POs,
  5039+ WOs and 1109 appointments in other shops, all excluded from the
  shop-363 reads.
- **Read-only guarantees**: GET-only probes; no database writes; no repo
  file touched except this report; `mvn test` not run; nothing pushed or
  merged.

## COVERAGE

- 561 probe records (`/tmp/qa-ops/probes.jsonl`): P1 18, baseline totals
  18, P2 90 (72 direction + 18 summaries), P3 113, P4 61, P5 64
  (including 10 clamping/error-shape probes), P6 162, P7 21 (18 grid +
  3 form NOTEs), P8 8, P9 6. Verdicts: 541 PASS, 17 SKIP, 3 NOTE,
  0 FAIL.
- Baseline totals (html page-derived vs SQL COUNT, all equal):
  categories 423, groups 74, usage 386, tracks 70, labor employees 778,
  prices 231, labor codes 1204, employees 768, appointments 43,
  inventory low 1341, history 287, on-order 38, purchasing 403,
  vehicles 3315, customer vehicles 186, closed WOs 14989, open WOs 278,
  counter tab 0.
- SKIP inventory (all verified dataset gaps, not product gaps):
  - `parts-categories` `parent` — no row has a parent category (0/423).
  - `employees` `phone` — all 778 employees have empty phone.
  - `appointments` `vehicle` — all 1109 rows asset-less; `notes` — 0
    non-empty notes.
  - `inventory-history` `WO #` — 0 shop-363 movements link to a work
    order.
  - `inventory-on-order` / counter tab — range column has no non-null
    values.
  - P4 N/A (no number/date columns): parts categories, parts usage,
    labor tracks, customer vehicles.
  - Counter tab filter probes — empty page at probe time (concurrent
    self-cleaning fixture churn).
- Sort columns exercised (≥2 per page, both directions): categories
  name/code; groups description/percent1; usage partNumber/
  partDescription; tracks description/trackId; labor employees
  employee/minRate; prices code/hourlyRate; labor codes
  code/defaultHours; employees name/hireDate; appointments
  customer/startsAt/minutes; inventory low partNumber/onHand; history
  partNumber/occurredAt/quantityChange; on-order partNumber/onHand;
  purchasing number/total; vehicles unit/year; customer vehicles unit;
  closed + open WOs number/received; counter tab number.
- Re-run procedure: from `/tmp/qa-ops/` run `python3 pagecfg.py` (all 17
  configs) then `python3 counterprobe.py`; results append to
  `probes.jsonl`/`probes.log`; `python3 aggregate.py` rolls up verdicts.
  The app must be listening on 8091 (dev profile, shop 363).