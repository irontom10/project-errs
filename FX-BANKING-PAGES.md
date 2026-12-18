# FX-BANKING-PAGES.md — banking page sweep (fx-probe-banking-pages)

Lane: `fx-probe-banking-pages` · branch `worker/fx-probe-banking-pages` ·
base `339aa96` (main) · worktree `/tmp/opencode/wt-fx-probe-banking-pages`.

Scope: every BankingPageController mapping, both write profiles (disposable
MySQL errs_db_2 via MockMvc dev-profile battery; portable H2 MODE=MySQL via
`--experiment` launch), the live 8091 dev instance (read-only GET sweep), and
SQL ground truth for every zero-row probe (QA-5). Fixture marker `PBP`
(+ `PBPW` portable), all fixtures deleted in `@AfterEach` / app teardown.

**Mapping count note:** the lane brief said 36 mappings; the controller
actually carries **34** (`grep -c "Mapping(" BankingPageController.java` =
34, single controller, no banking mappings elsewhere). The brief overcounted
by two; all 34 are swept below.

## Mapping matrix (34 mappings)

Statuses from the RED-first battery (`BankingPageProbeTest`, 16 dev tests)
and the live 8091 GET sweep (30 probes, all correct pre/post-fix — the
fixes are all write-path). F-code = probe family (QA house rules).

| # | Mapping | Probe | Verdict |
|---|---------|-------|---------|
| 1 | GET /accounts | list, search `zzznomatch` 0 rows, edit nav | GREEN |
| 2 | GET /accounts/new | empty form | GREEN |
| 3 | GET /accounts/{id} | planted 200 / missing 404 / `abc` 400 | GREEN |
| 4 | POST /accounts | F4 width, F9 date/money, required, dup 409 | **FIXED** (F4 text + money) |
| 5 | POST /accounts/{id} | edit round-trip, dup-vs-sibling 409 | **FIXED** (same caps apply) |
| 6 | POST /accounts/{id}/delete | in-use guard 409, delete 302, repeat 404 | GREEN |
| 7 | POST /accounts/types | name cap 50 (pre-existing) | GREEN |
| 8 | POST /accounts/types/delete | in-use guard 409 (fixture account carries type) | GREEN |
| 9 | GET /print/accounts | mode=all 200 / mode=none 400 | GREEN |
| 10 | GET /register | list, search family + negative controls, views | GREEN (windowed-Balance semantics documented) |
| 11 | POST /register/transactions | F4 money, F7 payee required, dup 409, voided-number reuse | **FIXED** (fitWidth) |
| 12 | POST /register/transactions/{id}/void | void recompute: balances/DSum ignore void rows | GREEN |
| 13 | POST /register/transactions/{id}/clear | cleared leaves uncleared view (windowed balance) | GREEN |
| 14 | POST /register/print-marked | marked set persists | GREEN |
| 15 | GET /register/print | mode=register / mode=marked | GREEN |
| 16 | GET /register/transactions/{id}/stub | planted 200 / missing 404 | GREEN |
| 17 | POST /register/transactions/{id}/stub | line cap 255 (pre-existing), round-trip | GREEN |
| 18 | POST /prefs | letterhead caps (pre-existing trim50), default-account F7 (pre-existing) | GREEN |
| 19 | GET /recon | summary cells, bankBalance F9, account F7 | **FIXED** (template ISO date) |
| 20 | POST /recon/anchor | anchor round-trip, no-transaction anchor, money F4 | **FIXED** (fitWidth) |
| 21 | GET /deposit | receipt picker, unlinked receipts | GREEN |
| 22 | POST /deposit | negative 400, zero 302 (schema floor), over-width 400, relink 409 | **FIXED** (fitWidth + signum) |
| 23 | GET /deposit/{id} | planted 200 / linked-check 409 / missing 404 / `abc` 400 | GREEN |
| 24 | GET /print/deposit/{id} | planted 200 / missing 404 | GREEN |
| 25 | GET /drawer | drawer day, totals | GREEN |
| 26 | POST /drawer/day | date F9, negative 400, over-width 400, at-width 302 | **FIXED** (fitWidth) |
| 27 | POST /drawer/use-cash-draw | gate toggles Yes/No, page reflects | GREEN |
| 28 | GET /pay-types | list + ambient rows | GREEN |
| 29 | POST /pay-types | F7 otPayTypeId dangling 400, defaultExpAcct F7 (pre-existing), desc cap 20 | **FIXED** (otPayTypeId) |
| 30 | POST /pay-types/{id} | rename round-trip, cap 20/8 (pre-existing), missing 404 | GREEN |
| 31 | POST /pay-types/{id}/delete | OT-consumer guard 409, delete 302, repeat 404 | GREEN |
| 32 | GET /pay-types/quick-list | ambient rows render, columns | GREEN |
| 33 | GET /print/drawer | drawer print | GREEN |
| 34 | GET /print/check/{id} | planted face (payee, NumWord amount, ABA/account) / missing 404 | GREEN |

Legacy form anchors (frmBankAccounts, frmCheckWriter, frmCheckReconciliation,
frmDeposit, frmCashBegin/Date/DrawToday, frmPRPayType family) all map to
ERRS routes with affordances present in templates — no gaps.

## CONFIRMED & FIXED (RED-first, one commit each)

1. **`53499cd`** `fix(banking): cap accountNumber/bankName at VARCHAR(50)` —
   F4: both columns were uncapped; over-width escaped as MySQL 1406 / H2
   strict-VARCHAR Invariant 500 on BOTH profiles. RED:
   `accountF4WidthEdges` (500→400), portable twin line 136.
2. **`4609b5f`** `fix(banking): Money.fitWidth on every banking money input` —
   F4 money: `paymentAmount`, `depositAmount`, `lastStatementBalance`,
   beginning balance and anchor balance bypassed `Money.fitWidth(19,2)`;
   18-digit inputs overflowed DECIMAL(19,2) as Invariant 500. House shape
   already used by the AutosImport banking block. RED:
   `accountMoneyWidthEdgesF4`, `registerWriteEdgesF7F9Money`,
   `depositLifecycle`, `drawerDayUseCashDrawAndRange`, portable twin.
3. **`fb7fdb6`** `fix(banking): reject negative explicit deposit amounts` —
   explicit `-5.00` escaped CHECK `ck_check_deposit` as Invariant 500 on
   both profiles; zero stays the documented schema floor (register-written
   deposits keep the service-level > 0 rule). RED: `depositLifecycle`.
4. **`5e0dca8`** `fix(banking): validate otPayTypeId existence` —
   F7: dangling OT reference persisted (the delete guard proves the
   reference matters); now a labelled Validation, same requireRef shape as
   `defaultExpAcct`. RED: `payTypeCrudAndQuickList`.
5. **`0018230`** `fix(banking): recon anchor date ISO` — the recon summary's
   `lastStatementDate + ' / ' + balance` concatenation rendered Thymeleaf
   locale-short (`12/18/26`) instead of the module ISO shape every other
   banking cell uses (`2026-12-18`). RED:
   `reconControlsAndAnchorStateMachine`. Template-only fix.

RED battery: **`590e7b2`** `test(banking)` — 16 dev tests + 1 portable test
covering all 34 mappings; 7 dev + 1 portable RED shapes pre-fix, 9 dev
contracts GREEN pre-fix (documented in the commit message).

## CONFIRMED-NOT-FIXED (documented semantics, no defect)

- **Windowed Balance** (register `view=uncleared`): the running Balance
  recomputes over the RETURNED rows only, not the all-view prefix.
  BankingReportsTest asserts the same shape — documented, pinned in
  `voidClearRecomputeBalances` (-50.00/-75.00 windowed vs -150.00/-175.00
  all-view).
- **Voided check numbers**: `nextCheckNumber` MAX includes voided rows
  (legacy semantics); voided numbers free up only via explicit entry (the
  dup filter excludes void rows). Pinned in `registerWriteEdgesF7F9Money`.
- **Zero deposit**: CHECK allows >= 0; zero is the schema floor (pinned).
- **GET on POST-only routes** (`/accounts/types` etc.) falls through to the
  `{id}` route and a non-numeric id is a 400 (F9) — the router shape, not a
  defect.

## SUSPECTED

- `BankingReportsTest:169` clock divergence: NOT reproduced — the class
  passed inside the full suite and GREEN alone under the lock (1/1).
  Treated as a transient of an earlier concurrent run; no action.

## HANDOFF (product decisions — not fixed unilaterally)

1. **`deleteBankAccountType` unknown name is a silent no-op** (302, no
   existence check; BankingService:412). Legacy parity unclear — the legacy
   frmBankAccounts type delete may well have been silent too. Product call:
   keep silent, or surface NotFound/Validation like the account delete.
2. **Two keys for one concept**: ShopPreferences company tab carries
   `useCashDrawer` (migration 012 field) while banking reads/writes
   `USE_CASH_DRAW_KEY = "useCashDraw"`. One user toggle, two preference
   keys — they can diverge. Product call: pick one key and migrate.
3. **customer_contacts.notes TEXT gap** (from the OC-notes lane, adjacent
   surface): already recorded there; no banking action.

## PRE-EXISTING FAILURES

- `EngineWorkorderTest.fullLifecycleWithArPosting` — 409 vs 200 at :106,
  documented pre-existing (lane brief); the suite's single failure.
- `BankingReportsTest:169` — suspected clock divergence did NOT reproduce:
  GREEN in-suite and GREEN alone under the lock. No action taken.

## Suite verdict

- Full suite under `/tmp/errs-tests.lock`: **988 run, 1 failure** —
  `EngineWorkorderTest.fullLifecycleWithArPosting:106` (409 vs 200), the
  documented pre-existing failure; 0 errors, 0 skipped. Baseline 971 +
  this lane's 17 new tests = 988. No new failures.
- `BankingReportsTest` alone: **GREEN (1/1)** — the suspected :169 clock
  divergence did not reproduce in-suite or alone.
- Banking lane classes: `BankingPageProbeTest` 16/16 GREEN,
  `BankingWidthPortableTest` 1/1 GREEN, plus the pre-existing
  BankingPageTest/BankingServiceTest/BankingReportsTest.

## Method notes

- Dev battery: `@ActiveProfiles("dev")`, shared disposable errs_db_2
  (docker `errs-engine-db`, port 33080, shop 363), marker `PBP`, drawer
  fixtures on `dbToday().plusDays(2)` to avoid ambient-today collisions.
- SQL ground truth before every zero-row verdict (`/tmp/probe-banking.sql`
  + ad-hoc); ci-collation substring search verified against `LIKE '%pbp%'`.
- Live sweep: 30 read-only GET probes on 8091 (no redirect), planted
  marker rows `PBPL-1`/`PBP Live Payee` for id-scoped routes, deleted after.
- Portable twin: `--experiment` launch, CSRF + setup/skip flow,
  app-POST seeding; proves the width caps hold on H2 MODE=MySQL
  (strict VARCHAR/CHECK — the oc-notes H2-pass lesson inverted: H2 rejects
  what the old code let through, so the caps must be service-side).
- 8091 was NOT restarted (probe read-only); it serves the pre-fix build,
  which is fine because every fix is write-path and the battery renders
  templates through the full context.