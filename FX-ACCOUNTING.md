# FX-ACCOUNTING — accounting write-path probe report (fx-probe-accounting-writes)

- Branch `worker/fx-probe-accounting-writes`, cut from main at `01a0fda`.
- Commits: `a683b60` (fix), `2462c99` (battery), this report commit. Local only — nothing pushed.
- Scope probed: AR payments/allocations/refunds, GL adjustments, period close,
  chart maintenance, GL account setup — both API (`/api/v1/accounting/**`) and
  page/form (`/accounting/**`) routes, through defect-class lens F4 (width
  caps), F7 (FK reference existence), F9 (garbage parse), plus
  allocation/state guards.
- Environment: shared disposable MySQL (docker `errs-engine-db`, port 33080,
  `errs_db_2`, shop 363), `@ActiveProfiles("dev")`, test steps under
  `flock -w 7200 /tmp/errs-tests.lock`. Fixture hygiene: customers planted via
  `CustomerService` and removed with `TestEnv.deleteCustomerFixtures`
  (id-scoped FK-safe closure); ledger accounts and manually-posted journal
  entries deleted by id in `@AfterEach`; the setup test restores original slot
  codes in `finally` and deletes only the pref keys it created. No name
  sweeps. The 2099 close window was SQL-verified empty of posted
  revenue/expense activity (2026-12-18, shop 363) before the close probes ran.

## Results

| Run | Result |
|---|---|
| Battery, RED (pre-fix) | 33 run, **8 failures** — all `expected:<400> but was:<500>`, all F4 |
| Battery, GREEN (post-fix) | 33 run, 0 failures, 0 errors |
| Full suite (under lock) | **927 run, 1 failure, 0 errors, 0 skipped** — the single failure is the documented pre-existing `EngineWorkorderTest.fullLifecycleWithArPosting` (see below); `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind` passed this run |

Counting note: the mission referenced `scripts/count-surefire.py`; that script
does not exist in this repository (only `scripts/fixture-sweep.sql` under
`scripts/`). Counts were taken directly from `target/surefire-reports/TEST-*.xml`
(927/1/0/0; battery class 33/0/0 within the suite).

DEPLOYMENT.md §5 caution about plain `./mvnw test` (BackendApplicationTests
against a remote shared DB) did not materialize: the full suite ran clean
apart from the one known pre-existing failure.

## CONFIRMED & FIXED

All eight RED probes were **F4 width-cap defects**: over-width input reaching
the database and surfacing as MySQL errors wrapped by `EngineDb` into
`ErrsException.Invariant("database failure: ...")` (`EngineDb.java:141`) →
HTTP 500. Mechanism verified empirically against the disposable server under
`STRICT_TRANS_TABLES` (session-scoped TEMPORARY tables, zero pollution):

- DECIMAL(19,2) overflow → `ERROR 1264 (22003) Out of range value`
- VARCHAR(500) / TEXT overflow → `ERROR 1406 (22001) Data too long`
- 21845 CJK characters = exactly 65535 bytes (the TEXT-cap arithmetic)

### 1. DECIMAL(19,2) money overflow (4 probes: API + page × payment + adjustment)

Every amount column behind the accounting write surface is DECIMAL(19,2)
(17 integer digits max): `customer_payments.amount`,
`customer_payment_allocations.amount`, `journal_lines.debit/credit`.

- **Payment amount / allocation amount** (API `amount` + `allocations[].amount`;
  page `amount` + `allocAmount`): `1e999` and 18-digit values parsed fine at
  the boundary and hit the insert → 1264 → 500. Strict-mode allocation sums
  that match the payment (e.g. Dr==Cr==1e999 balanced adjustments) pass the
  service's balance check, so the sink is reachable with balanced data.
- **Adjustment line amount** (both surfaces): same sink via
  `journal_lines.debit/credit`.

**Fix** (once per class, at the edge-validation path, not per field):

- `AccountingService.amount(Object, String)` — `Money.fitWidth` (HALF_UP to
  scale 2, then integer-digit width check) over `Boundary.money`, used at the
  payment edges: `AccountingApiController.postPayment` (payment + allocation
  amounts) and `AccountingPageController.postPayment` (payment + allocAmount).
- `Money.fitWidth(l.amount(), 19, 2, "line amount")` inside the
  `AccountingService.postAdjustment` line loop — the convergence point of the
  API and page adjustment edges.

Over-width is now a labelled 400 (`"<field> too large: max 17 integer digits
and 2 decimal places"` / `"<field>: ..."`), never a 500 and never a silent
truncation; rejected writes leave zero residue (asserted: payment counts and
posted-entry counts stay 0). Exactly-at-width stays accepted (QA-3).

### 2. Adjustment memo / line-description overflow (4 probes)

- **Reason > 65535 UTF-8 bytes** → `journal_entries.description` is TEXT,
  counted in **bytes** under utf8mb4 (a char-count cap still lets CJK
  through): 21845 CJK chars + 1 ASCII = 65536 bytes → 1406 → 500.
- **Reason > 500 characters mirrored into line descriptions**: a line without
  its own description mirrors the reason into `journal_lines.description`
  (VARCHAR(500), **characters**) → 501 chars → 1406 → 500.
- **Explicit line description > 500 characters** (API + page) → same sink.

**Fix**: `capBytes(desc, 65535, "reason")` (byte-counted, mirrors
`PurchasingService.capText`) and `capChars(lineDesc, 500, "line description")`
(covers both the explicit description and the reason mirror) in
`AccountingService.postAdjustment`. Exactly-at-width contract preserved: the
500-character reason probe posts successfully and round-trips
(`apiAdjustmentReasonExactlyAt500CharsAccepted`).

## CONFIRMED NOT FIXED

None. Every confirmed defect (all 8 RED probes, one defect class — F4) is
fixed. The remaining observations are SUSPECTED (contract ambiguity, below)
or documented engine behavior (refunds, below), not defects.

## SUSPECTED

- **Statement read on a nonexistent customer returns a silent EMPTY 200**
  (`customerName: null`, zero balance, no rows) on both
  `GET /api/v1/accounting/statement/{id}` and the page route, while sibling
  reads (`glEntry`, `chartEdit`) answer 404. Not a crash and not a write
  surface; 404-vs-empty is an integrator contract decision for the read
  surface. Pinned as the current behavior by
  `statementNonexistentCustomerPinsCurrentBehavior` (including the real-
  customer name contrast), so a future change is a deliberate test edit.

## HANDOFF (engine / integrator — outside module scope)

- **Refunds are engine-unsupported (kb/08 O7)**: `ArService.refund` throws
  State 409 *before any database write* on every surface — verified for a
  valid customer, a nonexistent customer, and any amount (API and page).
  There is no refund write path to guard; garbage refund amounts are still
  boundary 400s (parsed before the engine call). Implementing refunds is
  engine work; the new write path will need the same edge guards (amount
  `fitWidth`, allocation sums, refund ceiling).
- **`payment_method` ≤ 30 cap lives engine-side** (`ArService.java:100-109`,
  QA F4 sweep) — cited, not re-fixed; pinned for the accounting surface by
  `apiPaymentOverWidthMethodIs400`. If the engine cap moves, keep that probe.
- **Close-period journal amounts are engine-derived** (SQL SUMs over
  DECIMAL(19,2) columns; `JournalPoster` does not width-check). Theoretical
  overflow would require ~10^17 of real posted activity — not an edge-input
  defect; engine-owned if ever addressed.
- **Statement 404-vs-empty decision** (see SUSPECTED).

Already-covered surface cited, not re-probed: reference cap + malformed
payment fields + refund-without-amount (`ArBoundaryValidationTest`, incl.
`reference` 113 chars → 400), page-form null-allocation handling + page
happy path (`ArPaymentFormTest`), adjustment balance/zero/negative/line-count/
foreign-shop (`GlAdjustmentTest`), close re-close/non-equity/unknown/empty/
inverted + API/page duplicate (`GlCloseTest`), chart blank/type/duplicate/
parent-cycle/foreign/404-edit (`GlChartEditTest`), setup unknown/inactive/
blank + round-trip (`GlSetupTest`), grids (`ArGridTest`, `AgingGridTest`,
`GlGridTest`, `ChartGridTest`, `StatementsGridTest`), payment-types CRUD
(fx-probe-system-utils).

## PROBE MATRIX

Statuses: PASS (contract held), DEFECT→FIXED (was 500, now labelled 400),
SUSPECTED (pinned, integrator decides), HANDOFF (engine/integrator).

| Route | Probe | Status |
|---|---|---|
| POST /api/v1/accounting/ar/{id}/payments | happy: two fully-allocated payments, balance 0 | PASS |
| 〃 | F4 amount overflow (`1e999`, 18-digit) + matching allocation overflow | DEFECT→FIXED |
| 〃 | F4 allocation amount overflow | DEFECT→FIXED |
| 〃 | F4 method > 30 chars | PASS (engine cap, cited) |
| 〃 | F7 nonexistent customer (real customer unaffected) | PASS |
| 〃 | F7 nonexistent invoice → 400 + header-row rollback | PASS |
| 〃 | F7 foreign-customer invoice → 400 + rollback both customers | PASS |
| 〃 | F9 garbage amounts (`abc`/`NaN`/blank/`12,50`) | PASS |
| 〃 | state: empty allocations / over / under / over-invoice-ceiling | PASS |
| 〃 | state: duplicate invoice in list → 400 + full rollback (status flip reverts) | PASS |
| 〃 | well-formed huge nonexistent id (2^53+1) → existence guard, not FK 500 | PASS |
| POST /api/v1/accounting/ar/{id}/refund | 409 documented on any state; garbage amount 400 first | PASS (HANDOFF: engine refund impl) |
| POST /accounting/ar/{id}/payment (page) | F4 amount + allocAmount overflow | DEFECT→FIXED |
| 〃 | F7 nonexistent customer | PASS |
| 〃 | happy path | cited (`ArPaymentFormTest`) |
| POST /accounting/ar/{id}/refund (page) | 409 documented | PASS (HANDOFF) |
| POST /api/v1/accounting/adjustments | happy: balanced entry posts, `glEntry` verifies kind/status/desc | PASS |
| 〃 | F4 line-amount overflow (raw sums balance at 1e999) | DEFECT→FIXED |
| 〃 | F4 reason > 500 chars (mirror → line VARCHAR(500)) | DEFECT→FIXED |
| 〃 | F4 reason > 65535 UTF-8 bytes (TEXT) | DEFECT→FIXED |
| 〃 | F4 explicit line description > 500 chars | DEFECT→FIXED |
| 〃 | exactly-at-width: 500-char reason posts + round-trips | PASS |
| 〃 | F7 nonexistent account / inactive account | PASS |
| 〃 | F9 garbage date / missing date | PASS |
| POST /accounting/adjustments (page) | F4 amount overflow; F4 line description > 500 | DEFECT→FIXED |
| 〃 | F9 garbage date | PASS |
| 〃 | happy path | via shared service (API test) + cited (`GlAdjustmentTest`) |
| POST /api/v1/accounting/chart | happy: create → edit (rename + deactivate) | PASS |
| 〃 | F4 code/name exactly-at-width (40/200) accepted; over-width 400 | PASS (existing `saveAccount` caps) |
| 〃 | F7 bad parent → 400 labelled | PASS |
| 〃 | F9 garbage numeric id → 400 | PASS |
| POST /accounting/chart (page) | F9 garbage id | PASS |
| 〃 | blank/type/duplicate/cycle/foreign/404 | cited (`GlChartEditTest`) |
| POST /accounting/setup | round-trip: override one slot → engine rebuild → restore in finally | PASS |
| 〃 | F4 over-width code → 400 via existence guard, no partial save | PASS |
| 〃 | unknown/inactive/blank slots | cited (`GlSetupTest`) |
| POST /api/v1/accounting/close | F9 garbage `from` / missing `from` | PASS |
| 〃 | state: future empty period (SQL-verified empty) → 400 "activity"; inactive equity → 400 | PASS |
| POST /accounting/close (page) | F9 garbage date | PASS |
| 〃 | re-close/non-equity/unknown/empty/inverted/duplicate | cited (`GlCloseTest`) |
| GET /api/v1/accounting/statement/{id} | nonexistent → silent empty 200 (`customerName:null`) | SUSPECTED (pinned) |
| GET /accounting/statement/{id} (page) | nonexistent → 200 | SUSPECTED (pinned) |
| GET /api/v1/accounting/ar/abc, /api/v1/accounting/gl/abc, /accounting/statement/abc | garbage path ids → 400 (type-mismatch handler), never 500 | PASS |

## PRE-EXISTING TEST FAILURES

- `EngineWorkorderTest.fullLifecycleWithArPosting` (`:106->call:59`,
  `expected:<200> but was:<409>` on reclose) — documented as reproducing on
  main; failed identically in this run. Not chased (per mission); unrelated
  to the accounting write surface (this campaign touches no workorder code).
- `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind` — documented
  full-suite-context flake (passes alone); **passed** in this run.

Suite total this run: 927 run / 1 failure (pre-existing) / 0 errors /
0 skipped. Green baseline context at `01a0fda`: 890/0/0 per campaign record
(plus test additions landed between that record and the branch point;
927 − 33 battery = 894 non-battery tests in this run).