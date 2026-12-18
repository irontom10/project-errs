# QA-OFFICE.md — unified list grid verification, round QA-1

QA agent `worker/qa-office` @ `642e354` (lists-r3 merged), 2026-12-15.
Independent HTTP + SQL verification of the 14 assigned ListGrid pages against a
live dev instance (shop 363 HIST) and a portable-profile instance (H2, default).
QA only — no code, template, config or test was modified; the only repo file
added by this round is this report.

**Headline:** 711 dev probes → **710 pass, 1 fail** (GL `from>to` edge case).
154 portable probes → **125 pass, 29 fail**, collapsing to **2 root causes**,
both MySQL-isms in grid SQL that break on H2 — and portable is the DEFAULT
profile, so both ship to every fresh install.

## VERDICTS

| Route | Page | Probes | Verdict | Note |
|---|---|---|---|---|
| `/reminders` | Due reminders | 53 | PASS | Status dropdown + 7 column filters, due/dueMileage ranges, sort order == SQL order; 47 HIST rows |
| `/reminders/internal` | Internal reminders | 36 | PASS | Sparse HIST data (dates/employee codes NULL/empty) — probes adapted to data shape, all green |
| `/canned/list` | Canned datasheet | 48 | PASS | Global reference data (no shop scope by design); default `active` filter verified against SQL (483 active / 530 all) |
| `/system/users` | User management | 46 | PASS | Legacy PK column dropped (Username/Employee/Active/Credentials/Created); 62 users > 50-row default page — pagination verified |
| `/ap` | AP bills | 54 | PASS | Posted scope = 251 bills; Total/Paid/Balance full-list sums exact (8850.00 / 1288.02 / 7561.98, delta 0.00) |
| `/ap/payments` | AP payments | 52 | PASS | `paidAt:desc` legacy default preserved and verified; Amount sum 2828.02 exact over 134 rows |
| `/ap/sublets` | AP sublets | 54 | PASS | WO-scoped shop filter (`deleted_at IS NULL`); Cost/Sale sums exact (43986.5760 / 48135.4180 over 376 rows) |
| `/accounting/chart` | Chart of accounts | 47 | PASS | Balance = posted D−C; sum 31156.12 exact over 81 accounts — equals GL net sum (ledger consistent) |
| `/accounting/gl` | GL transactions | 63 | **PARTIAL** | 62 probes green (incl. 25,924-row net sum exact); **F1**: `from>to` returns 200 empty instead of 400 |
| `/accounting/aging` | AR aging | 54 | PASS | Bucket expression matches SQL over the whole 710-row list; Total/Paid/Due sums exact (49591.71 / 512.18 / 49079.53) |
| `/parts` | Parts search | 48 | PASS | 22,668 rows; sort/filter/pagination green; subquery column expressions (vendor/group/location/on-hand) cross-checked |
| `/inventory` | Inventory on-hand | 49 | PASS | 9,937 part×location rows; On-Hand ledger sum exact (632.0000) |
| `/customers` | Customer maintenance | 52 | PASS | 10,045 rows; address/contact subselect expressions cross-checked via SQL membership |
| `/vendors` | Vendor maintenance | 55 | PASS | Engine `vendorBalanceSql` expression verified; Open Balance sum 7571.98 exact over 6,779 rows |

Deferred pages (`/accounting/ar`, `/accounting/statements`, `/system/zip-codes`,
`/system/vehicle-catalog`): **not probed** (0 requests), per campaign split.

## FAILURES

### F1 — GL `from>to` accepts an inverted range with 200 (dev; LOW)

```
curl -s -o /dev/null -w '%{http_code}' \
  'http://127.0.0.1:8092/accounting/gl?from=2026-12-15&to=2026-12-01'
# expected 400 (matrix P9: "reject min>max with 400"), observed 200
```

- **Observed:** 200, empty state "No entries in range."
  SQL evidence: `SELECT COUNT(*) FROM journal_entries WHERE shop_id=363
  AND entry_date >= '2026-12-15' AND entry_date <= '2026-12-01'` → **0**
  (the empty page is consistent, just not a validation error).
- **Expected:** 400 Validation. The shared grid's own column date filter
  *does* reject the inverted case — control probe
  `?f_dateMin=2026-12-15&f_dateMax=2026-01-01` → **400** — so the page-level
  `from/to` is the only range on the page without the order check.
  `AccountingPageController.gl` → `AccountingService.glGridPage` appends
  `>= ?` / `<= ?` without comparing; `GlGridTest.invalidRangeInputIsRejectedAtTheEdge`
  covers only `from=not-a-date` → 400, so the port report's "validated at the
  edge" holds for malformed dates only.
- **Severity:** LOW — edge-case UX deviation (empty list instead of an error);
  no data impact; identical on portable.
- **Minimal suggested fix:** in `glGridPage` (or the controller), when
  `from != null && to != null && from.isAfter(to)` throw
  `ErrsException.Validation("from: start exceeds end")`, mirroring
  `ListGrid.filters`' date-range validation.

### F2 — portable: every date **Max** filter 500s (`DATE_ADD`) — HIGH

```
curl -s -o /dev/null -w '%{http_code}' -b <cookie> \
  'http://127.0.0.1:8093/reminders?f_dueMax=2026-12-31'   # 500 (f_dueMin → 200)
```

- **Observed:** 500, `Function "date_add" not found ... [90022-240]` (H2
  2.4.240, `MODE=MySQL`). `ListGrid.filters` emits
  `<expr> < DATE_ADD(?, INTERVAL 1 DAY)` for every date column's Max.
  20 failing probes across 9 pages (reminders ×4, internal ×2, users ×2,
  ap ×4, payments ×2, sublets ×2, gl ×2, customers ×2); every Min-only,
  numeric and text probe is green.
- **Expected:** 200 with inclusive ending-day semantics (matrix P4).
- **Severity:** HIGH — portable is the default profile; every fresh install
  500s as soon as any date-Max filter is submitted (including via live search,
  which sends the full filter state).
- **Minimal suggested fix:** `ListGrid.filters` line 72 — replace
  `DATE_ADD(?, INTERVAL 1 DAY)` with `TIMESTAMPADD(DAY, 1, ?)`. Verified on
  both engines: MariaDB 11 (`TIMESTAMPADD(DAY,1,'2020-01-01')` → 2020-01-02)
  and H2 2.4.240 MODE=MySQL (→ 2020-01-02 00:00:00, compares correctly
  against DATE columns). One-line change; no semantics change on MariaDB.

### F3 — portable: `/accounting/aging` dead page-wide (`DATEDIFF`) — HIGH

```
curl -s -o /dev/null -w '%{http_code}' -b <cookie> \
  'http://127.0.0.1:8093/accounting/aging'   # 500
```

- **Observed:** 500, `Invalid value "curdate" for parameter "date-time field"
  ... [90008-240]`. H2 resolves `DATEDIFF` with a date-time **field** as first
  argument; MySQL's two-arg `DATEDIFF(d1, d2)` (days between) is unsupported.
  `AccountingService.AGING_BUCKET` uses `DATEDIFF(CURDATE(), i.issued_on)` in
  the row SELECT — so the whole page 500s on baseline, sort, text filter and
  every range probe (9 failing probes; the min>max probe still 400s because
  validation precedes SQL).
- **Expected:** 200 (empty state on a fresh shop is fine).
- **Severity:** HIGH — one of the 14 campaign pages is entirely dead on the
  default profile.
- **Minimal suggested fix:** `AGING_BUCKET` — replace
  `DATEDIFF(CURDATE(), i.issued_on)` with
  `TIMESTAMPDIFF(DAY, i.issued_on, CURDATE())` (sign-preserving:
  `DATEDIFF(a,b)` ≡ `TIMESTAMPDIFF(DAY, b, a)`; verified on both engines →
  9479). `TIMESTAMPDIFF` already works on H2 (the AP Age column uses it and
  `/ap` baselines green). Keep the legacy `aging()` read and `bucket()` in
  step per the expression's sync comment.

## PORTABLE COMPATIBILITY

Instance: default profile (no `--spring.profiles`), H2 file store at
`/tmp/qa-office/portable-data` (`--errs.data-dir` override so the repo stays
clean), port 8093, first-run setup via `/setup` + `ERRS_SETUP_TOKEN`, import
skipped (EngineOnboardingTest flow). Onboarding itself works: setup → 302 →
import prompt → skip → authenticated home.

Findings and severities: **F2 (HIGH)** and **F3 (HIGH)** above — both are
MySQL-isms in grid SQL that H2 2.4.240 `MODE=MySQL` does not absorb.
Suggested fixes are one-liners each, verified against both engines.

What passed on portable (125 probes):

- Baselines + grid markers (`data-live-list`, controls, pager, body) on 13/14
  pages — empty states render ("No bills match.", "No entries in range.", …);
  `/system/users` and `/accounting/chart` render with their seeded/created rows.
- Sorts (asc/desc) on all 14 pages; text filters (`LIKE ? ESCAPE '!'`);
  number ranges and min>max → 400 on all pages; date **Min** filters → 200;
  date min>max → 400 (validation precedes SQL everywhere).
- GL page-level `from/to`: valid range 200, malformed date 400 (plain
  comparisons — no DATE_ADD involved); `from>to` 200-empty, matching dev (F1).
- Hostile input (`%`, script tags) — no 500s.

MySQL-ism scan of grid SQL (read `ListGrid.filters` + ported services' column
SQL, then probed): `TIMESTAMPDIFF(DAY, DATE(x), CURDATE())` (AP Age) ✅,
`CURDATE()` ✅, `DATE(x)` ✅, `GROUP_CONCAT(... ORDER BY ... SEPARATOR ', ')`
(parts Location) ✅, `CONCAT_WS` (reminders Customer/Vehicle) ✅,
`LIKE ... ESCAPE '!'` ✅, `TRUE`/`FALSE` literals ✅, `COALESCE(CONCAT('',
date),'')` ✅, `TIMESTAMPADD` ✅ (after F2 fix form), `DATEDIFF(d1,d2)` ❌
(F3), `DATE_ADD(d, INTERVAL 1 DAY)` ❌ (F2). No other breakage found.

## METHOD

- **Dev instance (8092):** `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
  -Dspring-boot.run.arguments="--server.port=8092"` from this worktree;
  MariaDB 127.0.0.1:33080 `errs_db_2`, `errs.shop-id=363` (HIST); CSRF
  disabled, but probes still authenticate. Zero ERROR lines in the app log
  across all 711 probes.
- **Portable instance (8093):** `./mvnw spring-boot:run
  -Dspring-boot.run.arguments="--server.port=8093 --errs.data-dir=/tmp/qa-office/portable-data
  --errs.open-browser=false"` with `ERRS_SETUP_TOKEN`; default profile → H2.
- **Auth:** dev user `qa-office` (user_id 192, `is_owner=1`, shop 363) inserted
  via SQL with a fresh BCrypt hash (python `bcrypt`, `$2b$` — accepted by
  Spring's encoder), per the CsrfFormTokenTest fixture pattern; session cookie
  kept in probe jars. Portable owner `qaowner` created through `/setup`
  (shop "QAPortable"). Both artifacts remain in their stores.
- **Probing:** `/tmp/qa-office/gridprobe.py` (dev) and
  `/tmp/qa-office/portableprobe.py` (portable) — python3 urllib + cookie
  jars; per probe: route, params, HTTP status, extracted row/header/pager
  values, verdict; results in `run-all3.log` / `portable-run.log` + JSON.
  SQL cross-checks via `mysql --batch -N` against `errs_db_2`, run
  back-to-back with each HTTP probe. Row parsing strips tags/entities; order
  cross-checks compare HTTP sequences against `ORDER BY <expr>, <tie>` with
  collation-aware normalization (UCA punctuation artifacts in HIST data —
  e.g. `g-s`/`g&w`, control-char part numbers — are accepted when the SQL
  sequence agrees).
- **Matrix coverage per page (dev):** P1 baseline+markers+headers; P2 sorts on
  2 columns (text + number/date) each with SQL sequence equality, direction
  monotonicity, and asc/desc mirror (mirror restricted to lists ≤ 500 rows —
  first-500 windows of larger lists differ by design); P3 every text column
  with a data-derived substring, SQL membership subset check + count parity
  using the grid's own escaped LIKE predicate; P4 min>max → 400 and midpoint
  ranges with bounds + SQL count parity + ending-day inclusion (desc-ordered
  window so end-date rows are in view); P5 `page=2&size=10` + pager-pages ==
  `ceil(SQL COUNT/10)` + page-1/page-2 disjointness; P6 `' OR 1=1--`,
  `<script>alert(1)</script>`, `%`, `!` — no 500, no SQL error text, escaped
  reflection, literal-wildcard count parity; P7 header labels and sort keys
  free of PKs (legacy-PK pages users/reminders/sublets/payments/bills
  confirmed dropped); P8 full-list numeric sums vs shop-363-scoped SQL sums
  (bills total/paid/balance, payments amount, sublets cost/sale, chart
  balance, GL net, aging total/paid/due, inventory on-hand, vendor balance);
  P9 GL from/to range, bounds, count, ending day, malformed date.
- **Concurrency:** another agent process ran suites against `errs_db_2` during
  QA (test shops; `vendor_bills` spans 1,179 shop ids). Shop 363 was stable:
  key counts identical before/after the full run (reminders 47, users 62,
  posted bills 251, issued invoices 710, GL entries 25,924, accounts 81);
  every P8 delta was 0.00 — no re-runs needed, no MATERIAL deltas. One
  portable session-timeout re-login (30-min idle) mid-verification; no data
  impact. `canned_jobs` is global; count parity held within each run.

## COVERAGE

Dev probes per page (P1–P9 where applicable): reminders 53, internal 36,
canned 48, users 46, ap-bills 54, ap-payments 52, ap-sublets 54, chart 47,
gl 63, aging 54, parts 48, inventory 49, customers 52, vendors 55 —
**711 total, 710 pass**. Portable: 14 baselines + markers, 14 sort pairs,
14 text filters + hostile inputs, 13 number ranges (+min>max), 13 date
columns × 4 range forms, GL from/to trio — **154 total, 125 pass** (29 fails
= F2 ×20 + F3-page ×9).

Deferred pages: 0 probes (integrator-owned this round).

---

# Round QA-2 (integrator): the four deferred pages, 2026-12-15

Integrator follow-up on QA-1's deferral ("Deferred pages: 0 probes,
integrator-owned this round"). Dev profile, port 8095, shop 363 HIST,
HEAD after the range-validation merge. Read-only HTTP probes + SQL
ground truth via the `errs-engine-db` container socket. No code,
template or test modified by this round; this section is its only repo
change.

## VERDICTS

| Route | Page | Probes | Verdict | Note |
|---|---|---|---|---|
| `/accounting/ar` | AR detail | 17 + 4 SQL-backed | PASS | Shared customer grid; q, column filters, creditLimit range (min>max → 400), sort, pagination, hostile inputs; total pages 63 == ceil(1565/25) |
| `/accounting/statements` | Customer statements | 15 + 1 SQL-backed | PASS | Same grid, q passthrough verified (ACC TEST → 25 rows, all match) |
| `/system/zip-codes` | Zip autofill | 14 + 2 SQL-backed | PASS | Inline-edit grid; q=Holtsville → 3 rows all match; total pages 1661 == ceil(41502/25); city/state/stateName render via input value attrs (see anomalies) |
| `/system/vehicle-catalog` | 4 tabs (makes/models/engines/transmissions) | 32 + tab 400 | PASS | Per-tab sort/filter/q/pagination; unknown tab → 400; no PK columns or fields |

**Headline: 121 matrix probes → 121 pass; 9 SQL-backed sharpened
checks → 9 pass. Zero product defects found.** Three probe artifacts
were chased to ground and are documented below so the next round does
not re-chase them.

## SQL-BACKED CHECKS (not vacuous)

- AR `q=ACC TEST` → SQL 35 matches; grid page 1 = 25 rows, every name
  contains the fragment (ci); 2 pages == ceil(35/25).
- AR `f_creditLimitMin=1` → exactly 7 rows, all 500.00; SQL: 7 of
  1,565 alive customers have `credit_limit >= 1`.
- Negative controls (`q=zzznomatch`) → 0 rows on AR and zip pages.
- Totals: customers 1,565 → 63 pages @25; zips 41,502 (all shop 363,
  all cities non-empty, 40,993 with state) → 1,661 pages @25. Both
  exact.

## ANOMALIES INVESTIGATED — NOT PRODUCT BUGS

1. **Models-tab `q=Del` matched all 6 rows.** Correct behavior:
   "Mo**del**" contains "del" under `utf8mb4_unicode_ci`; the raw SQL
   predicate returns 6 over the same fixture data. The probe had
   borrowed its fragment from the *Delete* button text — pick filter
   fragments from data columns, and prefer negative controls over
   "rows <= baseline" when the baseline page is full.
2. **Zip page city/state cells looked empty.** Extractor artifact:
   those cells are inline-edit `<input>` elements; raw HTML carries
   `value="Holtsville"` / `value="NY"` / `value="New York"`, matching
   the DB row exactly. Text-only tag-stripping reads them as empty —
   cell extraction on ListGrid pages must also read input `value`
   attrs.
3. **AR Credit Limit column empty on page 1.** Genuine NULL data
   (only 7 customers have limits); `NULL` rendering as an empty cell
   is legitimate.

## SUSPECTED (report-only, no fix this round)

- **Customers are not shop-scoped.** `customerGridPage` (AR,
  statements, and the `/customers` list) selects
  `FROM customers c WHERE c.deleted_at IS NULL AND (…)` — the
  `customers` table has no `shop_id` column, while `errs_db_2` holds
  542 distinct shop_ids and balances ARE shop-scoped
  (`ArService.customerBalanceSql`). One shop's AR list therefore
  shows every shop's customers. This may be deliberate (shared
  customer base across a multi-shop group — the legacy A2K shape) or
  a scoping gap; either way it is a schema/product decision
  (migration + shared-customer semantics), not a QA fix. Flagged for
  Jesse.
- Dev DB carries test-fixture residue (`Grid Make/Model/Engine …`,
  `ACC TEST …` customers) from suite runs against `errs_db_2`.
  Cosmetic, dev-only.

## PORTABLE

`ZipCodeService` and `VehicleCatalogService` SQL is
LIKE/ESCAPE/COALESCE/TRIM/CONCAT only — no MySQL-isms (scanned). The
AR/statements path adds nothing MySQL-specific beyond QA-1's already
fixed aging expression. No portable instance spun up this round; the
grid machinery itself is H2-covered by the suite.

## COVERAGE

Matrix per page (P1 baseline+markers, P2 sort asc/desc + unknown-sort
400, P3 q + column filter, P4 numeric range + min>max 400 (AR only),
P5 pagination, P6 hostile inputs ×4, P7 identifier scan): ar 17,
statements 15, zip 14, vc-makes 13, vc-models 16, vc-engines 13,
vc-transmissions 16, tab-validation 1, plus 13 SQL-backed ground
truths — **134 total, 134 pass**.

---

# Round QA-3 (integrator): write paths + edge width caps, 2026-12-15

QA-1 and QA-2 were read-only rounds; the write paths on the deferred
pages were never probed. This round batteries them against the live
dev instance (port 8095, shop 363) with self-cleaning fixtures, finds
one real defect class, and fixes it. No push, per policy.

## BATTERY (pre-fix)

| Probe | Result |
|---|---|
| addMake blank | 400 Validation ✓ |
| addMake valid | redirect, row visible, id extractable ✓ |
| addMake duplicate | 409 Duplicate ✓ (`uq_vehicle_makes_shop`) |
| deleteMake missing id | 404 NotFound ✓ |
| delete cross-shop | impossible — `requireExists` is shop-scoped ✓ |
| zip create blank / duplicate / valid / update missing | 400 / 409 / redirect / 404 ✓ |
| **addMake 300-char** | **500** ✗ — F4 |
| addModel bogus makeId | accepted (orphan) — SUSPECTED, no FK by schema design |

## F4 — overlong input reaches the database and surfaces as 500

`MysqlDataTruncation: Data truncation: Data too long for column
'name'` wrapped as `ErrsException.Invariant("database failure: …")`
→ HTTP 500. Reachable: `vehicle_engines.description` is varchar(50) —
realistic engine descriptions overflow it; zip state is varchar(8),
city varchar(64). Strict mode rejects (verified: no silent truncation
on either dialect), so the failure mode is a 500 on ordinary typing,
not data corruption.

### Fix (this commit)

Column-width caps at the service edge, mirroring the Boundary
convention (400 at the edge, never a raw DB failure as 500):

- `VehicleCatalogService`: `require(s, max, field)` + `optional(s,
  max, field)` — make/model name 255, engine description 50,
  transmission code 64 / description 50.
- `ZipCodeService`: `cap(s, max, field)` — zip 20, city 64, state 8,
  state name 64; applied on create and update.

Widths verified identical in `portable-v1.sql` and MySQL
(information_schema), so the caps are correct on both dialects; the
check is Java-side, hence dialect-neutral by construction.
Overlong input → `ErrsException.Validation("… too long (max N
characters)")` → 400.

### Tests

- `VehicleCatalogGridTest.oversizedInputIsRejectedAtTheEdge` — RED
  first (`Invariant: Data too long for column 'name'`), GREEN after.
- `ZipCodesGridTest.oversizedZipFieldsAreRejectedAtTheEdge` — create
  and update paths, self-cleaning fixtures.
- Both include boundary cases: exactly-at-width input is still
  accepted (and cleaned up).
- Full suite: full suite **456/456** clean (one `EngineJournalTest` concurrency flake during the first run traced to a second app instance sharing the dev DB/workdir during the suite — passes isolated and in the clean re-run; not related to this fix).

## LIVE RE-VERIFICATION (post-fix battery)

15/15 checks against the fixed instance: 300-char make → 400 (was
500), >50-char engine → 400, 21-char zip → 400, 65-char city → 400;
blank → 400, valid → 302, duplicate → 409, missing → 404; exactly-
at-width engine accepted → 302. All fixtures self-cleaned (DB verified
zero QA3 residue).

## SUSPECTED (report-only)

- **Orphan model accepted**: `vehicle_models.make_id` has no FK
  (index only); `addModel(99999999, …)` inserts and the grid renders
  the make empty via LEFT JOIN + COALESCE. Schema designed without
  FK; the UI constrains via the make dropdown. Flagged, not fixed.
- **Width caps exist only on these two pages**: other write paths
  (customer/vehicle/part forms) pass raw form values to inserts and
  share the F4 class. A systematic sweep (caps or column widening)
  is a product-scope decision.
- Carried from QA-2: customers are not shop-scoped (global pool
  across 542 shop_ids; balances are shop-scoped).
---

# Round QA-4 (integrator): core WO/estimate surfaces + the reports
# range gap, 2026-12-15

QA-1/2/3 never probed the shop's most-used flow: the open work-order
and estimate lists, their tabs, and the detail pages. This round
batteries them live (dev profile, port 8095, shop 363), statically
audits the write-form field wiring, and closes a reports gap. No
push, per policy.

## LIST + DETAIL SURFACES — CLEAN

- `/workorders`: 50 of 82 open WOs (SQL-exact), markers, hostile
  inputs absorbed, pagination correct, no PK headers.
- `/workorders/tickets`: tab routing exact — `tab=estimates` → 302
  `Location: /estimates`, `tab=counter` → 302 `Location:
  /workorders/tickets?tab=counter`, bogus tabs → 400. Counter tab:
  0 rows == SQL (no unpaid counter sales on HIST) + empty state.
- `/estimates`: 19 rows == SQL, all date cells render M/D/YYYY.
- DATE_FORMAT (the portable alias) renders correctly on both list
  types; NULL received_at → '' via COALESCE.
- q search: membership verified across number/CUSTOMER/VEHICLE
  columns (customer-fragment 8 rows, vehicle-fragment 4 rows,
  number-fragment 2 rows, zzznomatch → empty).
- Sorts monotonic both directions (string/ci); unknown sort → 400.
- Detail pages: `/workorders/560` + `/estimates/33` render,
  nonexistent ids → 404, `/workorders/new` → 200.

Probe artifacts chased to ground (NOT product bugs, recorded so the
next round does not re-chase): column-index mistakes ×3 (rendered
columns are WO#/Customer/Company/Received/Model/Status — the SQL
SELECT's id columns are not rendered), and urllib following 302s
(curl confirms the redirects).

## STATIC FORM AUDIT — CLEAN (no silent drops)

Template field ↔ controller consumer cross-check on the WO/estimate
write forms: `salesTaxRate` (edit form → `updateWoEdit`, with
DECIMAL(9,6) scale validation + partial-submit semantics),
`method` (complete/re-close handler), `cannedJobId` (@RequestParam,
WO + estimate), `partNumber` → `resolvePartId` (unresolved numbers
stay description lines — legacy tolerated), `vendorName`/`vendorId`
→ `resolveOrInternal`. Every template field has a consumer; every
controller key has a source.

## REPORTS: SEMANTICS VERIFIED, GAP FIXED (F5)

Per-family from/to semantics spot-checked across 10 report files:
families that consume the params treat them as period ranges (GL
trial balance with 1900→now defaults, AP purchases `dateRange` on
bill_date, customer history `< to+1`, AR aging, inventory
`InvSql.dateClause`); the balance sheet ignores them entirely. No
as-of family reads `from`. The earlier "different semantics" scoping
note conflated reports with the vehicle from/until LINK dates
(write-path data — legitimately different).

**F5**: inverted `from>to` on any report rendered a silently empty
report on every range-consuming family — page view, print, api json,
api csv alike (QA-OFFICE F1 contract violated; matrix P9). Fixed at
the `ReportParams` canonical constructor — the single chokepoint all
five controller construction sites (and the `export()` pass-through)
go through. Same contract and message as `Boundary.dateRange`
("from: start exceeds end"); one-sided and equal ranges stay valid.

Red: `/reports/view/com-family?from=2026-12-15&to=2026-12-01` → 200.
Green: 400. Sweep extended with 5 report probes + valid-range 200 +
a constructor unit test; full suite **457/457**.

## FLAKES SEEN (no action)

- `EngineJournalTest.concurrentPostersNeverCollideOnEntryNumber`
  (QA-3 note): second app instance sharing workdir/DB during the
  suite; passes isolated + clean re-run.
- `EngineReportsArMktFixTest.mailingLabelsAndPostcardsUseBilling
  Address`: failed once in-suite (0 of 5 rows), passes isolated and
  on full re-run. Its `run()` passes null/null from/to (the F5 fix
  cannot fire) and per-method UUID fixtures rule out tag collisions.
  Transient.

## COVERAGE

List/detail probes ~34 (first battery 24 + date/sort 5 + corrected
re-checks 5) + 2 redirect verifications (curl) + 6 static field
pairs + 10-file semantics spot-check. Suite 457/457.

---

# Round QA-5 (integrator): the reports battery + F6 setup brick +
# F7 create FK 500, 2026-12-15

The report families (107 of them) had never been rendered — only
their from/to semantics were checked (QA-4/F5). This round renders
every one on both profiles, and the fresh-install path produced two
more real defects. No push, per policy.

## REPORTS BATTERY — CLEAN ON BOTH PROFILES

- MySQL dev instance: registry endpoint lists 107 families; every
  one rendered via API JSON + page view — 106 at 200/200, no 500s,
  no error leaks. `inventory-single-ro` API 400 "requires filters
  'part' and 'wo'" — correct param validation (page renders the
  form).
- 9 zero-row families cross-checked against SQL — all legitimately
  empty on HIST: emp-punches/work-for-day (time_entries empty),
  core-usage (no core_charge>0), inventory-nonro (no non-RO
  negative movements among 815), inventory-stale (365-day default
  cutoff; 0 stale even at 90), parts-custom-sub (no vendor-linked
  WO parts), warranty (no wl.warranty=1), wo-closed-balance/
  wo-invoice-closed (zero closed WOs in shop 363).
- Portable H2 instance (fresh install): all 107 rendered 200/200 —
  no H2 dialect bugs in report SQL. (Empty-DB caveat: parse+execute
  proven, row-level H2 correctness covered by the suite's portable
  flows, not this battery.)

## F6 (FIXED): fresh portable installs were bricked at first run

GET /setup rendered the form — with a required "Setup authorization"
token — but `errs.setup-token` ships nowhere (no default, no docs,
no launch script, no workflow) and the non-dev check 403'd EVERY
setup POST when the expected token was blank. The DEFAULT install
profile could never create its first user. EngineOnboardingTest
masked it: the harness always passed `--errs.setup-token=<random>`.

Fix: the token is an operator lock — configured -> enforced
(constant-time compare, unchanged); unset -> allowed, with a visible
warning banner on the setup page (token field hidden when unset).

Red: EngineOnboardingTest.freshInstallWithoutConfiguredTokenAllows
Setup (403). Green 3/3. Live re-verified TWICE on fresh H2 data
dirs: setup page shows banner + no token field; POST -> 302 ->
/setup/import; skip -> authenticated dashboard; setup closes after
the first user (-> /login).

## F7 (FIXED): missing FK references on WO/estimate create -> 500

Found by the F6 live battery: WO create with a nonexistent
customerId -> H2/MySQL fk_wo_customer violation -> Invariant
"work order insert failed" -> 500. Same class as F4 (raw DB error
on bad input); the r2 sweep covered parse-level bad input
(Boundary), not well-formed-but-missing references.

Fix: `requireRef` existence checks in-tx before INSERT — createWo
(customer required; asset/employee when non-null), createEstimate
(customer; asset). Validation 400 "<ref> not found". Existence-only:
soft-deleted references keep today's behavior; the import path is
untouched (createWo/createEstimate have only the four controller
callers).

Red: EngineWorkorderTest.missingReferencesOnCreateRejectedAtTheEdge
+ EngineEstimateTest.missingCustomerOnCreateRejectedAtTheEdge (500).
Green 6/6 + 5/5. Live re-verified: bogus customerId -> 400.

Full suite **460/460**.

## OPEN (report-only)

- The FK-existence gap likely extends to other write paths (parts/
  labor/sublets/charges/punch/invoices/payments reference WO/
  invoice ids) — sweep awaiting green-light, same queue as the
  width-cap sweep.
- Creates against SOFT-DELETED references currently succeed (FK
  passes) — product decision whether create should reject them.
- Portable reports on POPULATED data (import snapshot + render) not
  covered by this battery — suite portable flows cover parts of it.

## COVERAGE

107 families x 2 surfaces x 2 profiles (428 renders) + 9 SQL ground
truths + fresh-install batteries x2 + suite 460/460.

## Round QA-6 — employees + appointments (untouched modules)

Route inventory against every probed surface showed two entirely
unprobed functional modules: employees (list/new/detail/edit/punch)
and appointments (list/edit/cancel). Ground truth: 270 employees
(257 active / 13 inactive), 13 appointments in shop 363 (all
cancelled), 349 total.

### Read battery (dev/MySQL, live 8095)

30/30 status-clean + content proofs: employee grid counts exact
against SQL (inactive 13, all 270, page 1 = 50), appointment
employee-filter membership (Appt Test rows only), apDate-filter
membership (2026-12-15 rows only), q=APPT customer membership,
sort monotonic (asc -> "Appt Test", desc -> "W Two"), detail pages
render, missing ids -> 400, hostile inputs clean, no PK leakage.
`listAppointments` (API list) confirmed caller-less — dead code,
left as-is.

### Write battery (fixtures, QA6- tagged)

Punch in/out cycle + no-open-punch 400 + notes edit (visible on
detail); appointment create/update/cancel/double-cancel (no-op
success)/update-cancelled (400 "unknown or non-scheduled").
Full-form semantics noted: an update POST omitting employeeId/notes
clears them (the edit form always submits them — UI path safe).

### F8 (FIXED): appointment grid filters bound raw against typed slots

`appointmentPage` bound the raw String employeeId/apDate against
the BIGINT/DATE slots. MySQL coerced garbage silently (empty
result); H2 threw a conversion error (Invariant 500) — one input,
two profiles, two behaviors. The numeric binding itself was proven
fine on H2 (valid filters pass — binding hypothesis disproven by
the portable test).

Fix: Boundary.id/Boundary.date validation at the edge + typed
binding (Long for the id slot, java.sql.Date for the date slot);
garbage -> 400 on both profiles.

### F9 (FIXED): employee date fields + FK references -> 500

saveEmployee passed hireDate/terminationDate raw into SQL — garbage
fell through to MySQL 1292 / H2 conversion errors as Invariant 500.
Now validated + normalized to YYYY-MM-DD (400).

F7-family (same convention as QA-5/F7, requireRef existence checks):
punch (employee + work-order refs), createAppointment
(customer/employee/asset), updateAppointment (customer/employee/
asset) — nonexistent refs were raw FK violations (500), now
Validation 400. Existence-only; soft-deleted refs keep behavior.

Red: EngineEmployeesTest.invalidEdgeInputsRejectedWith400 (hire
date 500) + PortableEmployeesAppointmentsTest.
appointmentFilterGarbageIsRejectedWith400 (employeeId=abc 500 on
H2). Green 10/10 (incl. both existing grid classes). Live re-
verified 9/9 on dev instance (garbage filters/date/refs -> 400;
valid create + filters still 200).

Full suite **463/463**.

## OPEN (report-only, QA-6)

- updateAppointment full-form semantics: a partial update POST
  clears omitted refs/notes (UI submits all fields — contract
  note, not fixed).
- cancelAppointment has no status guard: cancelling a completed
  appointment overwrites its status (product decision).
- updatePunchNotes with another employee's entryId is a silent
  no-op (employee-scoped UPDATE, 0 rows, success).
- listAppointments dead code (no callers) — same queue as
  dateRangeClause.
- Remaining FK-existence sweep: parts/labor/sublets/charges/
  invoices/payments line paths still unprobed (employees +
  appointments done this round).
- Customer detail depth (addresses/contacts/pricing/vehicles),
  vehicles module, bill detail pages, adjustments, categories/
  codes — next untouched clusters from the route inventory.

## COVERAGE (QA-6)

Route inventory (all controllers) vs probed surfaces; 30-check
read battery + 17-check write battery live; 2 portable tests;
suite 463/463.

## Round QA-7 — customer detail write paths

The customer LIST was covered in QA-2; the detail page and its
contacts/addresses write paths were not. Ground truth: 908
addresses, 336 contacts, 13 customer-pricing rows, 409 assets,
210 ownership links. Widths confirmed identical on both profiles
(migration 006 + portable-v1: company 200, names 100, taxRef 100,
type 40, source 64; contact name 200, role 100, email 254, phone
40; address recipient/lines 200, city/region 100, postal 20,
country char(2)).

### Defect hunt (live 8095)

Ten probes — seven defect paths all returned 500 where 400 was
owed, three baselines worked:

- F7-family: contact/address on a nonexistent path customerId ->
  FK violation -> Invariant 500 (fk_customer_contacts_customer /
  fk_customer_addresses_customer confirmed in schema).
- F9: garbage customerSince -> uncaught IllegalArgumentException
  from Date.valueOf -> 500.
- F4-family: 300-char company (max 200), 250-char contact name
  (max 200), 300-char address line1 (max 200), 3-char country
  (char(2)) -> raw truncation/conversion errors -> 500. This is
  the width-cap sweep QA-3 flagged for the customer forms —
  delivered here.

### Fix (F10)

CustomerService edge validation, all three classes in one pass:

- requireRef existence check on addContact/addAddress (parent
  customerId) -> Validation 400 "customer not found".
- date() through Boundary.date -> labelled 400 on garbage.
- cap() at every schema width on create/update/addContact/
  addAddress -> 400 "<field> too long (max N characters)"; null
  passes through (blank() already normalizes). Exactly-at-width
  stays accepted (QA-3 contract).

Read paths untouched: parent-scoped deletes (404 on mismatch) and
NotFound on get/softDelete were already correct.

Red: EngineCustomerTest.detailWritePathsRejectGarbageAtTheEdge
(8 assertions; Invariant/IllegalArgument where Validation
expected). Green 8/8. Live re-verified 12/12 on dev instance
(7 defect paths -> 400, 3 baselines -> 302, reads -> 200).

Full suite **464/464**.

## OPEN (report-only, QA-7)

- Customer pricing pages (customer_pricing/customer_contract_prices/
  pricing_matrix_tiers) live under the parts/pricing module —
  unprobed as a cluster.
- Vehicles module proper (list/detail/links/transfer) still
  untouched beyond the EngineCustomerTest lifecycle coverage.
- FK-existence sweep remainder: parts/labor/sublets/charges/
  invoices/payments line paths.
- Bill detail pages, adjustments, categories/codes — remaining
  untouched clusters.

## COVERAGE (QA-7)

Service read + schema-width audit (both profiles); 12-check live
battery; 8-assertion edge test; suite 464/464.

## Round FX-1 — display-total tolerance (VEGA session, Dec 17)

Green-light: Jesse Dec 17 ("find and fix all day non stop" toward the
New Year swap). Fixed the known defect: sorting closed WOs by Total
400ed on legacy rows with negative part quantity — displayTotals now
takes WoCalculator.computeTolerant (legacy return/credit rows,
negative tax rates and null money fields sum as stored; per-line
HALF-UP rounding matches SQL woTotal). EstimateViewService.estimateTotals
takes the same path. Strict compute stays on close-out/posting
(negativeHoursRejected contract unchanged).

Red->green: WoDisplayToleranceTest (engine fixture rows + pure
calculator contract). Affected battery 51/51 green. Commit b851db0.

Full suite 793: 6F+2E, all attributed away from this change —
WorkOrderClosedGridTest.searchScopesTotalsAndSortsApply = uncommitted
numericSort WIP in the shared tree (green at clean HEAD with the WIP
stashed); VehicleWritePathTest.oversizedVehicleFieldsAreRejectedAtTheEdge
+ ZipCodesGridTest.customerAddressFormWiresZipAutocomplete = red at
clean HEAD — ambient state: the Dec 17 10:55 wipe-import died
pre-fix (uq_part_alias; importer fixed in 89a3f73) and the shop was
never re-imported (mdb_source/part_aliases/external_record_links all 0);
remaining 5 = transient full-suite collisions (green alone).


- **Direct fix (integrator session)**: AR list opens sorted by balance highest first — `customerGridPage` gained a defaultSort overload, ListGrid.sort accepts key:dir fallbacks, the AR controller passes balance:desc (Jesse Dec 17: "when opening the ar list we should automatically sort by price highest first"). RED-GREEN via ArGridTest.arListDefaultsToHighestBalanceFirst; statements keep the name default. Commit 2123a05.

## OPEN (FX-1)

- **2026-12-18 driver merge + post-sweep DB repair**: fx-fix-fixture-hygiene
  merged FF 821bac4 (TestEnv AutoCloseable/closeAll + fixture-sweep.sql;
  sweep purged ~37k fixture shops) and fx-probe-purchasing-inventory-writes
  merged 01a0fda (F4 UTF-8 byte-counted width caps + F9 strict ISO dates).
  The sweep left the DB single-shop, reddening 9 ambient-foreign-shop tests
  (ShopScopingTest/ReportShopScopingTest/MileagePromptShopScopingTest FK to
  shop 365; GlChartEditTest/GlAdjustmentTest foreign ledger_accounts query).
  Repaired by DATA, not code: re-seeded shop 365 ('Shop Scoping Fixture
  365', sweep-proof name) + one shop-365 ledger account; the 5 classes went
  16/16 green; merged-main full suite 894 run / 1 failure = the documented
  pre-existing EngineWorkorderTest.fullLifecycleWithArPosting. 8090/8091
  restarted from merged main (pids verified, /purchasing /accounting
  /inventory 200 on 8091). CANDIDATE for a future lane: make the scoping
  tests plant their own foreign shop instead of reading the ambient floor.
- Shop 363 is empty pending the owner's Wipe & Import re-run (the
  importer fix landed; the two red-at-HEAD tests above should clear
  after re-import). Owner-gated — VEGA did not run it.
- numericSort WIP (ListGrid sortSql + three grids + H2GridSqlCompatTest)
  sits uncommitted in the shared tree and breaks
  WorkOrderClosedGridTest.searchScopesTotalsAndSortsApply — owner to
  finish or revert.
- Standing find-and-fix driver live: cron c2ee681fedd9, queue
  ~/.hermes/cache/errs-fx-queue.json, runbook
  ~/.hermes/cache/errs-fx-driver-prompt.txt.
