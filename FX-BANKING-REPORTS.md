# FX-BANKING-REPORTS — queue item fx-fix-banking-reports-planted

Lane: `worker/fx-fix-banking-reports-planted` (worktree cut from main `783bb81`).
Target: `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`
("planted Cash tender is inside the bucket" — expected true got false).
Test environment: shared disposable MySQL (docker `errs-engine-db`, host
port 33080, DB `errs_db_2`, shop 363), `@ActiveProfiles("dev")`, every test
step through `flock -w 7200 /tmp/errs-tests.lock`.

## CONFIRMED & FIXED

**Defect.** The cash-drawer bucket assertion is red between 19:00 and
midnight host-local time (and green otherwise — consistent with the
documented red runs on 2026-12-17 having been evening/overnight runs,
though their timestamps were not verifiable from this lane; the window
dependence is reproducible on demand, see below).

**Discrimination (fixture vs report query).** SQL-ground-truthed against
the dev DB and the code before changing either side:

- Report bucket predicate (`BankingCashDrawReport`): Checks/Cash sum
  `customer_payments` receipts with `DATE(p.received_at) = d.cash_date`
  (Cash = `payment_method <> 'CHECK'`). Verified **faithful** to production
  semantics — `BankingService` keys `cash_drawer_days` by an explicit
  `LocalDate` and buckets tenders by their received date; shop scope is
  correct; no collation trap (`payment_method` is `utf8mb4_unicode_ci`,
  `'Cash' <> 'CHECK'` is true; `received_at` is `DATETIME(6)` NOT NULL).
  **Predicate untouched.**
- Fixture (`BankingReportsTest`) **violates the bucket's date contract by
  mixing two clocks**: the drawer day is planted with
  `cash_date = TestEnv.dbToday()` — `CURDATE()` on the *unpinned* TestEnv
  connection, i.e. the container's **UTC** date — while the Cash tender is
  planted with `received_at = NOW(6)` evaluated on the *pinned* Spring dev
  connection (`connectionTimeZone=LOCAL&forceConnectionTimeZoneToSession`),
  i.e. the **host EST** date. Host is EST (UTC-5), container is UTC:
  between 19:00 and 24:00 local the UTC date runs one day ahead, so the
  planted tender lands in the *previous* day's bucket and `cash` collapses
  to the ambient sum for the planted date (< 10.00). Every other assertion
  in the method still passes (the `ending` check is self-consistent SQL
  arithmetic; the day-row filter matches the planted `cash_date`), which is
  exactly why only line 169 fails — matching the queue item's symptom.

**Fix (fixture side, once).** All fixture rows and the in-method anchors
now derive from ONE `TestEnv.dbToday()` value (`fixtureDay`): the check,
the deposit, the drawer day get `fixtureDay` as their date, and the Cash
tender gets `fixtureDay.atTime(12, 0)` instead of `NOW(6)`. The day-row
filter and the section-6 date-range query anchor to the same value. No
assertion was relaxed. `BankingCashDrawReport.java` and the rest of
`src/main` are unmodified.

**Commit.** `bd94c34` — fix(banking-reports): fixture clock mix (1 file,
`src/test/java/net/errs/internal/reports/banking/BankingReportsTest.java`,
+18/−8).

**Regression evidence (red→green).**

- RED (deterministic, on demand): with the *unfixed* tree,
  `flock -w 7200 /tmp/errs-tests.lock ./mvnw test -Dtest=BankingReportsTest
  -DargLine="-Duser.timezone=America/Chicago"` — JVM clock shifted to
  UTC-6 so the fixture's `NOW(6)` (2026-12-17 23:22 -06:00) disagrees with
  the container's `CURDATE()` (2026-12-18) — reproduces the queue symptom
  verbatim: `AssertionFailedError: planted Cash tender is inside the bucket
  ==> expected: <true> but was: <false>` at `BankingReportsTest.java:169`,
  1/1 failure. This also confirms the plain-time-of-day run at 00:22 EST
  was green (both clocks agree on the date), i.e. the defect is
  window-dependent, not constant.
- GREEN: the same skew-window command on the fixed tree: 1/1 pass.
- GREEN plain window: `./mvnw test -Dtest=BankingReportsTest` under the
  lock on the fixed tree: 1/1 pass.
- Full suite under the lock: 874 tests, BankingReportsTest green; the 5
  remaining failures are pre-existing/flaky and outside this domain (below,
  each reproduced on base `783bb81` without my change).

Ambient-data note (read-only SQL): at discrimination time shop 363 had 62
ambient Cash tenders on 2026-12-17 ($4,650 — parallel-lane fixture
residue) and none on 2026-12-18, which is what made the skew repro
deterministically red (bucket empty except the excluded planted tender).

## CONFIRMED, NOT FIXED

Full-suite failures reproduced on base `783bb81` (stashed working tree) —
none in this lane's domain, none caused by the fix:

1. `EngineReportsCustomerSelectorTest` ×3
   (`completePopulationMatchesSqlGroundTruth:211`,
   `newPopulationUsesCustomerSinceWindow:166`,
   `notseenPopulationIncludesNeverServed:154`) —
   `ErrsException.Validation: Customer population exceeds 10000 rows`.
   Global `customers` count is now **15,110** (DEPLOYMENT §8: `customers`
   is a global table; every `TestEnv.newEnv()` plants one more). The
   selector's 10,000-row population cap is exceeded by accumulated fixture
   growth. Needs an engine-report decision (raise/narrow the cap or a
   fixture-hygiene policy) — out of domain → HANDOFF.
2. `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142` —
   "open grid must render the legacy wording, not a token". Deterministic
   on base. `internal/workorder/**` is owned by another lane → HANDOFF.
3. `EngineJournalTest.concurrentPostersNeverCollideOnEntryNumber:123` —
   FLAKY: failed in the full-suite run and in one alone-rerun, but passed
   2/2 alone afterwards and passed on the base alone-run. Concurrency
   timing under load; engine domain → noted, not fixed.

## SUSPECTED

- None beyond the flaky journal test above. (No unconfirmed suspicions
  chased; per pacing, the single confirmed defect class was fixed once.)

## HANDOFF

To the integrator:

- **CustomerSelector 10k cap vs global customer growth** (items 1 above):
  the shared dev DB's `customers` table grows monotonically with parallel
  lanes' `TestEnv.newEnv()` shops (15,110 rows at time of writing; HIST
  import contributed the base population). Any report test that validates
  against the *whole* customer population will keep breaking as the count
  climbs. Owner: engine reports lane.
- **WoStatusDisplayTest** (item 2): deterministic red on base
  `783bb81` in the workorder tree — the lane that owns
  `internal/workorder/**` should pick it up; it will keep the full-suite
  gate red until then.
- **EngineJournalTest concurrency flake** (item 3): if the gate needs to be
  strictly green, the concurrency test needs load tolerance (retry or
  deterministic serialization); engine owner's call.
- No schema, migration, config or `src/main` changes were needed for this
  item; the banking report predicate was verified correct and untouched.

## PRE-EXISTING TEST FAILURES

As of the full-suite run on this lane (874 tests, `./mvnw test` under the
lock, log kept at `/tmp/fx-banking-reports-fullsuite.log`):

| Test | Nature | Reproduced on base 783bb81 |
|---|---|---|
| `EngineReportsCustomerSelectorTest.completePopulationMatchesSqlGroundTruth:211` | Validation: population > 10,000 (global customers = 15,110) | yes (alone-rerun, stashed tree) |
| `EngineReportsCustomerSelectorTest.newPopulationUsesCustomerSinceWindow:166` | same | yes |
| `EngineReportsCustomerSelectorTest.notseenPopulationIncludesNeverServed:154` | same | yes |
| `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142` | legacy wording assertion | yes |
| `EngineJournalTest.concurrentPostersNeverCollideOnEntryNumber:123` | flaky under load (2/2 green alone after) | passed on base alone-run; flaky |

`BankingReportsTest` — the queue item — is red→green fixed and green in
the full suite. Older campaign logs in the worktree root
(`logs-fullsuite-c*.log`, 502–523 tests) predate the current 874-test
suite and are not comparable.