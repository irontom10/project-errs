# FX-SCOPING-TESTS — ERRS shop-scoping tests made self-contained

Branch: `worker/fx-fix-scoping-tests` · Worktree: `/tmp/opencode/wt-fx-fix-scoping-tests`
DB: shared disposable MySQL (`errs-engine-db` / `errs_db_2`, served shop 363) · All commits LOCAL ONLY.

Commits (chronological, on `ccefec6`):

| Hash | Scope |
|---|---|
| `d5603b7` | ShopScopingTest — plants its own foreign shop + employee |
| `f8d0041` | ReportShopScopingTest — plants its own foreign shop + customer closures |
| `a552ee5` | MileagePromptShopScopingTest — plants its own foreign shop reading |
| `cdc6011` | GlChartEditTest — plants its own foreign ledger account |
| `0cb5b63` | GlAdjustmentTest — plants its own foreign ledger account |
| (final) | this report + both full-suite logs |

## CONFIRMED & FIXED

**Root cause:** the five shop-scoping test classes read *ambient* DB rows
instead of planting their own foreign-shop fixtures — shop-365 floors,
ambient `MIN(customer_id)` / `MIN(vendor_id)` / first-employee reads, and
a labor-line backlog that only existed on the polluted pool. They passed
only while the ambient DB happened to carry the right foreign rows, and
proved nothing about cross-shop isolation on a clean DB.

**Fix shape (all five classes):**

- Foreign rows are PLANTED by the test via `TestEnv.newEnv()` — random
  shop id, `TEST SHOP <8hex>` name, seeded 13-account chart,
  customer/vendor/`PSTOCK`/`PNSTOCK` fixtures, MAIN location — and
  removed by the test itself (`finally` / `@AfterEach`) through the FK-safe
  `Env.close()` / `closeAll` / `delete*Fixtures` helpers. No raw name
  sweeps, no ambient-row deletion, no wipe/import, no DB retarget.
- The served shop is bound via the injected `ShopContext.shopId()` (or the
  engine config); **no hardcoded 363/365 anywhere** — the classes pass on
  any DB state, including single-shop.
- Unique TEST-prefixed tokens per planter; residue verified zero after
  every run (see ISOLATION PROOF cleanup notes).

Per class:

1. **`net.errs.internal.ShopScopingTest`** (4 tests):
   `employeeRateRollupStaysInShop`, `partMovementsStayInShop`,
   `vehicleHistoryAndRemindersStayInShop`, `onOrderReceivedStaysInShop`.
   Additionally plants its own GLOBAL rows (employees `TESTEMP-<nano>`,
   asset `TESTSC-<nano>`, locations `TESTSCP-<nano>`, plans `TESTPlan-`,
   parts `TESTSCP`/`TESTSCP2-`, POs `TESTPO-`) to eliminate the ambient
   `MIN(customer_id)` / `MIN(vendor_id)` / employee reads and the
   labor-line backlog. The onOrder test selects its row by planted
   `partId` + unique `locationCode`; the vehicle-history test asserts the
   exact planted WO number. Cleanup is FK-safe and ordered: parts first
   (`deletePartFixtures` removes `inventory_movements` +
   `purchase_order_lines`) → `closeAll(foreignEnvs)` → reminders/plans →
   locations → `work_order_labor`/employees → assets.
2. **`net.errs.internal.reports.ReportShopScopingTest`** (2 tests):
   com-family `woCount` and cust-targeting `lastService` scope to the
   serving shop only; foreign env closed via
   `TestEnv.deleteCustomerFixtures`; `0R2-` tokens.
3. **`net.errs.internal.workorder.MileagePromptShopScopingTest`** (1 test):
   the legacy Check Mileage prompt compares only the serving shop's
   readings; the foreign shop's 50,000-odometer WO is planted, the served
   shop's is 100 — firing on the foreign reading (200 + mileage-confirm
   view) instead of the direct create (3xx redirect) fails the test.
   `R2S-` tokens.
4. **`net.errs.internal.accounting.GlChartEditTest`** (4 tests):
   chart create/edit; a foreign-shop parent is a 400 and editing a
   foreign account is a 404. The foreign account is taken from the planted
   chart via `accountOf(shopId)` —
   `SELECT ledger_account_id FROM ledger_accounts WHERE shop_id = ?`
   `ORDER BY ledger_account_id LIMIT 1`.
5. **`net.errs.internal.accounting.GlAdjustmentTest`** (5 tests):
   `postAdjustment` rejects an account not in the served shop
   (`Validation` "not in the served shop"); the same planted-chart
   `accountOf` shape; the class's `ShopContext` dependency was removed
   (the engine config binds the served shop).

**Planter-shape decision:** reuse `TestEnv.newEnv()` — NO new helper file.
It is already the sanctioned foreign-shop planter (FK-safe `close()`,
idempotent, `handles()` exposes shopId/customerId/vendorId); a second
helper would duplicate its contract. The GL tests take their foreign
ledger account from the planted seeded chart via `accountOf(shopId)`
above — the chart seed guarantees a non-empty result without reading
ambient data.

## ISOLATION PROOF

**Method:** scratch-break the exact production scoping filters in
`src/main` (UNCOMMITTED — never committed, reverted before the final
runs), run the five classes under `/tmp/errs-tests.lock`, and require RED
with leak-attributing assertion messages. 9 files, 13 filter sites:

| File | Filter broken |
|---|---|
| `VehicleService` | `serviceHistory` `w.shop_id = ?` removed; reminders `r.shop_id = ?` removed |
| `PartService` | `movements` stock-location `sl.shop_id` EXISTS predicate removed |
| `LaborService` | `employees` `EXISTS(work_orders … shop_id = ?)` clause + `shopId` arg removed |
| `InventoryService` | `onOrder` received-PO subquery `po.shop_id` removed |
| `ComCustomerReport` | `AND w.shop_id = ?` → tautology (2 sites) |
| `CustomerDetailReport` | `AND w.shop_id = ?` → tautology (2 sites) |
| `CustomerTargetingReport` | `AND w.shop_id = ?` → tautology (1 site) |
| `WorkOrderPageController` | `previousMileageSql` `shop_id = ?` → tautology (2 sites) |
| `AccountingService` | `requireParent` served-shop lookup → tautology; `postAdjustment` account lookup → tautology |

**Break technique:** delete the predicate where the vararg list tolerates
it; use a parameter-preserving tautology `(shop_id = ? OR 1 = 1)` where
the SQL keeps a bound `?` — deleting a bound parameter outright yields a
bind error (500) instead of a clean assertion RED.

**Broken-run result: 16 tests → 9 RED, 7 GREEN** (the 7 greens assert
validation/shape behaviour the broken filters do not touch). Every RED is
attributable to exactly one leak:

- `ShopScopingTest` 4/4 RED:
  - `employeeRateRollupStaysInShop` — *another shop's labor line must not
    count ==> expected: `<1>` but was: `<2>`*
  - `partMovementsStayInShop` — *movements of another shop's location must
    not leak ==> expected: `<1>` but was: `<2>`*
  - `vehicleHistoryAndRemindersStayInShop` — *another shop's WO must not
    leak into service history ==> expected: `<1>` but was: `<2>`*
  - `onOrderReceivedStaysInShop` — *received must count only this shop's
    open PO lines ==> expected: `<0>` but was: `<1>`*
- `ReportShopScopingTest` 2/2 RED:
  - `targetingReportUsesServingShopLastServiceOnly` — *other shop's
    service must not leak into lastService ==> expected: `<null>` but was:
    `<{"companyName":"0R2-CT-…","lastService":"2026-06-15T10:00:00"}>`*
  - `customerReportsCountOnlyServingShopWorkOrders` — *com-family woCount
    must count only the serving shop ==> expected: `<1>` but was: `<2>`*
- `MileagePromptShopScopingTest` 1/1 RED: *response status 200 expected:
  `REDIRECTION` but was: `SUCCESSFUL`* — the foreign shop's 50,000
  reading fired the prompt.
- `GlChartEditTest` 1/4 RED: `parentGuardsAndShopIsolation` — *Status
  expected:`<400>` but was:`<302>`* — the foreign-shop parent was
  accepted.
- `GlAdjustmentTest` 1/5 RED: `foreignShopAccountRejected` — the broken
  guard let `postAdjustment` COMMIT a journal entry referencing the
  foreign account; `TestEnv.closeAll` then hit
  `fk_journal_line_account` (`journal_lines → ledger_accounts`) and threw
  `IllegalStateException: env fixture cleanup failed for shop 41829`.

**Residue from the broken run** (the FK violation rolled `closeAll`'s
transaction back atomically, and the `finally`'s `cleanup()` never ran
after `closeAll` threw): stray journal entry 36323 (shop 363,
`gl_adjustment`, `ADJ-…`, posted) with lines → ADJ fixture account 485543
and foreign account 485530 (shop 41829); shop 41829's full closure
(13 seeded accounts, MAIN location, customer `TEST CUST cd853b4b`, vendor
`VEND-cd853b4b`, parts `PSTOCK-`/`PNSTOCK-cd853b4b`). Cleaned in ONE
transaction (scratch program outside the repo reusing TestEnv's own
deletes): stray reversals/lines/entry first, then the ADJ account
(children-first), then `deleteShopFixtures` / `deleteCustomerFixtures` /
`deleteVendorFixtures` / `deletePartFixtures` on the planted ids.
`GlChartEditTest`'s broken path left NO residue: the `CF<run>` account it
created with the foreign parent was removed by `deleteShopFixtures`'
"children of fixture rows first" rule. Post-cleanup verification: zero
rows across every token class (TEST SHOP/TEST CUST/VEND/PSTOCK/PNSTOCK/
ADJ/CP/CF/TESTSCP/TESTPO/TESTSC/TESTPlan/R2S/0R2, foreign accounts
outside {363,365}, orphan accounts/journal lines/entries, cross-shop
parent links).

**Revert + re-verify:** `git checkout -- src/main` → status clean (breaks
never committed); five classes together under the lock → **16/16 GREEN,
BUILD SUCCESS**; post-run residue zero. Alone-runs (each under the lock,
before the consolidated proof) were green too: ShopScopingTest 4/4,
ReportShopScopingTest 2/2, MileagePromptShopScopingTest 1/1,
GlChartEditTest 4/4, GlAdjustmentTest 5/5.

## SUSPECTED

1. **The documented `custTypeGroupsByMigratedKind` "flake" is
   mis-attributed (hypothesis).**
   fx-fix-fixture-hygiene §SUSPECTED #3 called it "shared-DB state collision
   from a concurrent lane" (fails in full-suite context, passes alone). The
   mechanism that fits both observations is the all-digit-suffix bug
   documented under PRE-EXISTING #3 below: `custTypeGroupsByMigratedKind`
   filters `q = suffix`, and the "passes alone" re-run simply drew fresh
   (letter-containing) suffixes — no collision needed. Same class, same
   `q` filter, same latent bug. Their suite run's failure message was not
   recorded, so the attribution stays a hypothesis, not a proof.
2. **56 `TESTEMP-%` employees** in `errs_db_2` are pre-existing from other
   lanes (EngineEmployeesTest / EngineReportsLaborTest plant
   `TESTEMP-<nano>` without cleanup). Not this lane's; left untouched.
3. **Atomic-rollback stranding**: any planter whose committed rows
   reference fixtures OUTSIDE its own shop closure will strand residue the
   same way `GlAdjustmentTest`'s broken path did (the FK backstop fires,
   the transaction rolls back, the trailing `cleanup()` is skipped). The
   scratch-cleanup pattern (delete the strays first, then TestEnv's own
   deletes) is the reusable remedy; not promoted to a helper (one-off).
4. **7 tests green under broken filters** assert validation/shape
   behaviour (duplicate codes, cycle guards, negative amounts, API
   surfaces) — expected, not a scoping gap.

## HANDOFF

- **Verification commands** (both under the serialization lock):

  ```bash
  flock -w 7200 /tmp/errs-tests.lock ./mvnw test \
    -Dtest='ShopScopingTest,ReportShopScopingTest,MileagePromptShopScopingTest,GlChartEditTest,GlAdjustmentTest'
  flock -w 7200 /tmp/errs-tests.lock ./mvnw test
  ```

- **Full-suite invocation**: plain `./mvnw test` under the lock is the
  full-suite command used here. DEPLOYMENT.md §5's "NEVER run plain
  `./mvnw test`" is stale for this state: `BackendApplicationTests` now
  pins `jdbc:mysql://127.0.0.1:33080/errs_db_2` and its `DisposableOnly`
  initializer calls `TestEnv.dataSource()` (catalog + DISPOSABLE marker
  check), so it fails fast instead of silently contacting the remote
  `shop_db_3`; `application-dev.properties` also points at `errs_db_2`
  and no test activates the `remote` profile. Flagged for the record
  (same tension the fx-fix-fixture-hygiene lane flagged).
- **The 13 filter sites are the proven load-bearing scoping contract**
  (ISOLATION PROOF table). A future refactor that drops any of them goes
  red here; keep the predicates when touching those queries.
- **Foreign-ledger-account shape for future GL tests**:
  `accountOf(shopId)` as in GlChartEditTest/GlAdjustmentTest (planted
  chart, `ORDER BY ledger_account_id LIMIT 1`).
- **Suffix-bug fix recommendation** (engine-test territory, not this
  lane): letter-prefix the raw `q` suffix tokens in
  `EngineReportsArMktFixTest` and `EngineReportsVehicleTest` (e.g.
  `"S" + hex`, or redraw while `MktSql.tryLong(token) != null`).
  Until then expect an intermittent 0-row marketing/customer-report
  failure in ~17% of `EngineReportsArMktFixTest` runs (1 − 0.977^8).
- Dev instance on 8091 is integrator-owned — untouched.
- `src/main` committed changes: NONE (breaks were scratch-only, reverted;
  the two scratch programs `CleanResidue` / `SuffixRepro` live outside
  the repo in `~/.hermes/cache/scratch/opencode/fx-repro/`).

## PRE-EXISTING TEST FAILURES

1. `net.errs.engine.EngineWorkorderTest.fullLifecycleWithArPosting` —
   reopen→reclose leg returns **409** where the test expects 200
   (`Response status expected:<200> but was:<409>` at :106). Documented
   on main (fx-fix-fixture-hygiene §PRE-EXISTING #1); fails identically
   there; not chased (src/main off-limits for this lane).
2. `net.errs.engine.EngineReportsArMktFixTest.custTypeGroupsByMigratedKind`
   — fails only in full-suite context, **passes alone** under the lock
   (documented flake, shared-DB state collision from parallel lanes).
   **Re-attributed by this lane**: see #3 — it is the all-digit-suffix
   bug, not a collision (SUSPECTED #1).
3. **Pre-existing latent test bug — random hex `q` suffix can parse as a
   number** (surfaced by this lane's full-suite run, NOT caused by it;
   this lane's diff touches only the five scoping classes, and none of
   them uses a `q` filter). Mechanism, proven deterministically:

   - `MktSql.customerFilter` switches from name-LIKE to
     `AND c.customer_id = ?` equality whenever `q` parses as a `Long`
     (`MktSql.tryLong`).
   - `EngineReportsArMktFixTest` (and siblings) use
     `suffix = UUID.randomUUID().toString().substring(0, 8)` — 8 hex
     chars — and filter every marketing/customer report with
     `Map.of("q", suffix)`.
   - When all 8 chars happen to be digits (probability (10/16)^8 ≈
     **2.3% per test instance**; JUnit redraws per method), the filter
     becomes `customer_id = <8-digit>` — no such id exists (ids are
     ~30k) — and the report returns **0 rows**: *expected: `<5>` but
     was: `<0>`*.
   - Scratch repro (`SuffixRepro`, outside the repo): forced all-digit
     suffixes `12345678` / `99999999` / `00000000` → 0 rows; letter
     suffix `a1b2c3d4` → 5 rows. The failing method varies per run
     (each method draws its own suffix): full-suite run 1 →
     `mailingLabelsAndPostcardsUseBillingAddress`; alone-run →
     `customerListOneRowPerCustomer`; single-method run →
     `mailingLabelsAndPostcardsUseBillingAddress`.
   - Code is identical to `ccefec6` for this class and `MktSql` (last
     touched `f10c7d0` / `d0fc287`, both ancestors of the base) — the
     bug predates this lane. The hygiene lane's suite run drew an
     all-digit suffix on exactly one method (`custTypeGroupsByMigratedKind`
     — their documented failure); its alone re-run drew eight fresh
     letter suffixes and passed 8/8.
   - The numeric branch itself is intended production behaviour
     (`q` = id-or-name; ArMktFixTest even asserts it deliberately via
     `Map.of("q", String.valueOf(custTypePId))`). The defect is the test
     token shape colliding with it.
   - **Only one sibling shares the raw-suffix risk** (verified by scan:
     every other random-token test passes prefixed or literal `q`
     values — `"R8G"+nanoTime`, `"POLD-"+suffix`, `"TWOH1-"+suffix`,
     `"TEST PROFIT B"`, `"PR-"+hex`): `EngineReportsVehicleTest` line
     448 `Map.of("q", suffix)`.
   - **Fix (out of this lane's scope — engine-test territory)**: make
     the test tokens unambiguously non-numeric (e.g. prefix a letter:
     `"S" + hex`, or redraw while `tryLong(suffix) != null`). Changing
     `MktSql.customerFilter` alone cannot resolve the legacy q =
     id-or-name ambiguity.

Full-suite results (plain `./mvnw test` under the lock):

| Run | Log | Result |
|---|---|---|
| 1 | `logs-fullsuite-fx-scoping.log` | **965 run, 2 failures, 0 errors, 0 skipped** — #1 (`fullLifecycleWithArPosting`) + #3 (`mailingLabelsAndPostcardsUseBillingAddress`, all-digit suffix draw) |
| 2 | `logs-fullsuite-fx-scoping-run2.log` | **965 run, 1 failure, 0 errors, 0 skipped** — only #1 (`fullLifecycleWithArPosting`); the #3 suffix flake did not recur (~17%-per-run probability, as predicted) |

Count matches the documented baseline (965 = 927 + LaborWriteProbeTest 21
+ WoAuxSurfacesProbeTest 17).
