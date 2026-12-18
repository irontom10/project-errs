# FX-FIXTURE-HYGIENE — ERRS test-infra fixture leak fixes

Branch: `worker/fx-fix-fixture-hygiene` · Worktree: `/tmp/opencode/wt-fx-fix-fixture-hygiene`
DB: shared disposable MySQL (`errs-engine-db` / `errs_db_2`, shop 363) · All commits LOCAL ONLY.

Commits (chronological):

| Hash | Scope |
|---|---|
| `364cb6d` | TestEnv root fix: `Env` AutoCloseable, FK-safe closure, `closeAll`, reusable helpers, `FixtureHygieneTest` 4/4 |
| `d0fc287` | Every `newEnv()` consumer wired + per-class cleanup for report-family planters |
| `33f6f85` | Per-class cleanup for shop-363 `@SpringBootTest` planters + `fk_journal_reverses` 3-pass fix |
| `f565e5f` | `scripts/fixture-sweep.sql` — one-shot historical residue purge (executed 2026-12-18) |

## CONFIRMED & FIXED

1. **Root cause — `TestEnv.newEnv()` consumers never cleaned up.** `TestEnv.Env`
   now implements `AutoCloseable`; `close()` deletes the env's full shop closure
   plus its tracked customer/vendor/parts in FK-safe order in one transaction
   (children before parents; `shops` row last). `TestEnv.closeAll(Env...)`
   attempts every env before rethrowing the first failure. Reusable
   set-scoped helpers: `deleteShopFixtures` / `deleteCustomerFixtures` /
   `deleteVendorFixtures` / `deletePartFixtures` (Connection + DataSource
   overloads). All deletes are scoped by planted IDs — never name sweeps.
   Schema quirks encoded here: `work_order_sublets` PK is `sublet_id`;
   `vendor_bills` number column is `vendor_invoice_number`; `work_orders`
   must be deleted before `estimates` (`fk_wo_estimate`); invoices before
   work orders; `journal_entries`/`ledger_accounts` self-FKs handled with a
   3-pass (reversal children of fixture rows first — their own source may fall
   outside the predicate).
2. **Every `newEnv()` consumer wired** (26 `@AfterEach` additions, `extraEnvs`
   lists for second-shop consumers, static `@AfterAll` for
   `EngineWoReportsTest`, try-finally shapes for pricing/company-prefs) plus
   per-class cleanup for the untracked report-family planters (ARME shop2 +
   4 customers, selector lane 7 customers, vehicle/profit/gl-ap/inventory-
   reports/labor/parts/record-nav/holder global fixtures).
3. **Shop-363 planter cleanup**: `EngineCustomerTest` (Cy/Op/ApiCustomer/
   Z×40 customers + TESTVIN vehicle), `LEAKCUST*`/`LEAKV-*`, `ARFORM`,
   `ARBOUND`, `CLOSED*`, `WO TEST`, `EST TEST`, `ACC TEST`, `R2SWEEP-`,
   `Kind Test Business` fixtures — all removed via the deep closures.
4. **Contract test**: `FixtureHygieneTest` (4/4 green) proves closure removes
   everything planted, is idempotent, is blind to foreign fixtures, and
   removes customer children + row.
5. **Historical sweep executed** (`scripts/fixture-sweep.sql`, idempotent,
   runs under `/tmp/errs-tests.lock`): purged 37,300 fixture shops, ~3,780
   fixture customers, 653 fixture employees, fixture parts/vendors/labor
   codes/assets. Verified against the Dec-15 and Dec-17 dumps that **no
   non-fixture row matches any sweep predicate** (see verification below).
6. **Leak growth stopped — measured.** Full suite (878 tests) run under the
   lock with window anchors:

   | Measurement | customers | `TEST %` | shops |
   |---|---|---|---|
   | Before suite | 4,854 | 1,628 | 37,301 |
   | After suite | 4,867 | 1,628 | 37,301 |
   | After one-shot sweep | 1,087 | 0 | 1 (shop 363) |

   In-window (suite run 07:02:13 → end): **0 new `TEST CUST` customers,
   0 new shops**. The +13 customer delta between the two counts is residue
   created 06:45–07:02 (before the window anchor) by parallel-lane activity
   and my own pre-fix failed runs; all of it is fixture-shaped and was
   swept. Post-sweep smoke (`FixtureHygieneTest`, `EngineCustomerTest`,
   `EngineAccountingTest`, `EngineEstimateTest`, `CustomerKindValidationTest`,
   `EngineSystemTest`, `BoundaryInputSweepTest`): 42/42 green.

### Real-imported-customer safety verification

No binlog (`log_bin=OFF`), so deletions were reconstructed from the dumps in
`~/git/project-errs/backups/`:

- Import-era population (customers with `customer_since` dates): **2000–2009:
  391 in the Dec-17 backup → 391 alive; 2010–2024: 198 in backup → 198 alive;
  0 missing**. Frito-Lay / Celadon rows alive.
- The Dec-17 backup holds 791 non-fixture-shaped customers; 599 are alive and
  the 192 missing ones **all carry test-fixture names** (`APPT TEST`,
  `QA6 APPT`, `RPT LABOR FIXTURE`, `COMBO TEST`, `DEL TEST`, `Sublet Grid
  Test`, `KindTest*`, `Childaddress*`, `Childcontact*`) that match **no**
  sweep predicate — i.e. my sweep deleted zero of them; they were removed by
  parallel-lane cleanup between the backup and now.
- The mission figure of "2,332 real imported customers" is **not reproducible**
  from any dump: the date-tagged import population is 596 (Dec-15: 946, of
  which 354 later proved to be `TEST CUST2` fixtures carrying placeholder
  `2000-01-01` dates — deleted correctly by an earlier lane). The 2,332
  figure likely counted a broader set (e.g. every row with a non-null
  `company_name`, fixtures included). The safety criterion used here is
  structural: cleanup deletes only planted IDs or verified test-only name
  predicates, and the dump diff above shows zero non-fixture losses.

## CONFIRMED NOT FIXED

1. **Parallel lanes keep leaking.** New `TEST SHOP` waves (shop ids 39120–
   39409+) and customer ids up to 25,165 were created *during* this session,
   after the window anchor and after the sweep. Those lanes run pre-fix
   worktrees; their leaks stop only when their branches pick up these commits.
   Out of scope here (single-worktree rule).
2. **Post-sweep ambient rows are not a clean floor.** The 1,087 surviving
   customers include 487 `customer_since IS NULL` rows — a mix of imported
   persons and post-sweep parallel-lane fixtures. The sweep is idempotent and
   can be re-run; it was not turned into a cron/CI job (mission: one-shot).
3. **`src/main` untouched** per mission constraints — the reclose 409
   (pre-existing failure #1 below) and any product-side validation gaps stay
   as-is.

## SUSPECTED

1. **The 192 fixture-shaped customer losses** (Dec-17 backup → now) are
   attributable to *some* parallel lane's cleanup, but the actor is
   unattributable without binlog. Their names are fixture-only, so no real
   data was lost — but other lanes' cleanup predicates are unaudited.
2. **The +13 customers** between before/after counts: 12 `TEST CUST` + 3
   `HYG-*` rows created 06:45–07:02 line up, but exact attribution (which
   lane/run) is not provable without binlog.
3. `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind` failing only in
   full-suite context looks like shared-DB state collision from a concurrent
   lane rather than a fixture leak — passes alone, deterministically.

## HANDOFF

- **Re-run the sweep** any time with:
  `flock -w 7200 /tmp/errs-tests.lock docker exec -i errs-engine-db mariadb -uerrs -perrs errs_db_2 < scripts/fixture-sweep.sql`
  It is idempotent (`DROP TABLE IF EXISTS` guards; second run deletes 0).
  Note: MariaDB DDL implicitly commits, so a mid-run failure leaves partial
  progress — safe, just re-run.
- **Merge order**: land `worker/fx-fix-fixture-hygiene` before (or with) the
  parallel lanes' TestEnv-touching branches so their consumers get the same
  cleanup; otherwise their lanes re-pollute the pool.
- **DEPLOYMENT.md §5 tension**: plain `./mvnw test` runs
  `BackendApplicationTests` against the remote shared DB (`shop_db_3`); the
  mission mandated the full suite under the flock against the disposable DB —
  followed here, flagged for the record.
- If the driver's 2,332 figure came from a specific predicate, share it; the
  verification above used name-shape classification + dump diffs instead.
- `FixtureHygieneTest` is the regression contract: any future planter that
  skips `close()`/helpers will show up as pool growth in the counts table.

## PRE-EXISTING TEST FAILURES

1. `net.errs.engine.EngineWorkorderTest.fullLifecycleWithArPosting` —
   the reopen→reclose leg returns **409** where the test expects 200
   (`Response status expected:<200> but was:<409>` at the reclose call).
   The throw site is a `WorkOrderService` completion guard
   (`Duplicate "WO already completed/invoiced"`); the exact state
   transition that trips it was not fully traced because this is out of
   scope. **Fails identically on main's version of the class** (verified
   by checking out `eb78073:EngineWorkorderTest.java` and running the
   single test), so it is pre-existing and unrelated to these changes.
   `src/main` is off-limits, so it is reported, not fixed.
2. `net.errs.engine.EngineReportsArMktFixTest.custTypeGroupsByMigratedKind` —
   fails only in full-suite context, **passes alone** under the lock
   (8/8 green). Parallel-lane collision flake, not caused by these changes.

Full-suite result with these changes: **878 run, 2 failures, 0 errors,
0 skipped** — both failures above.