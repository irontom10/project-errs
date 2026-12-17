# FX-BANKING-CLEANUP — fx-fix-banking-paytype-cleanup

Queue item: fx-fix-banking-paytype-cleanup (driver suite-verify 2026-12-17,
merged tree 7ce14b6). Domain: `src/test/java/net/errs/internal/banking` —
BankingPageTest fixture cleanup only. Output: one fix commit + this report.

## Root cause (verified)

- `BankingPageTest.clearBankingFixtures` ran `DELETE FROM pay_types WHERE
  shop_id = 363` (ALL shop pay types) so the banking empty states render
  deterministically.
- Migration 0024 (employee parity) added `employees.pay_type_id` with
  `fk_employee_pay_type`, and the HIST import backfilled **14 ambient
  employee rows** onto the **11 imported pay types** (pay_type 2 ×7, 10 ×2,
  11 ×5 — verified in errs_db_2, 2026-12-17; every reference resolves to an
  in-scope shop pay type).
- The FK (RESTRICT) blocks the delete: `SQLIntegrityConstraintViolation`
  "Cannot delete or update a parent row" at `BankingPageTest.java:88`.
  Deterministic while backfilled employees exist — every full suite run hit
  it; documented as the suite's single pre-existing error in
  FX-CUSTOMER-PRICING and in fx-probe-vehicles' 841-test run.
- Verified the empty-state assertion needs the FULL wipe (not a
  fixture-scoped delete alone): `BankingService.payTypes()` selects all shop
  pay types and both pay-type templates render "No pay types" only when the
  row set is empty — with the 11 ambient rows kept, the hint never renders.
  Hence null+delete+restore, per the lane rule's restore-semantics note.

## Fix — 739da14 (test infra only, BankingPageTest)

- `clearBankingFixtures`: immediately before the pay_types delete, null the
  in-scope references — `UPDATE employees SET pay_type_id = NULL WHERE
  pay_type_id IN (SELECT pay_type_id FROM pay_types WHERE shop_id = 363)`.
  The scope is exactly the rows being deleted; out-of-scope references stay
  untouched. The rest of the cleanup order is intact.
- `emptyStatesRenderWithStatusbarAndLegacyPrompts`: snapshots the ambient
  pay_types rows (all 15 columns, including the import timestamps) and the
  employee references before the wipe, and restores them in `finally`
  (rows first, then references — the FK needs the parents). The shared dev
  DB persists, so the legacy imports must survive the suite; they are
  restored byte-exact (verified post-run: 11 rows with original ids and
  `created_at` values; 14 references with the original 2/10/11 mapping).
- No src/main, migration, AutosImport, ListGrid, build-file or template
  changes.

## RED/GREEN evidence

- **RED** (class alone, under lock): `flock -w 7200 /tmp/errs-tests.lock
  ./mvnw test -Dtest=BankingPageTest` → Tests run: 3, Failures: 0,
  **Errors: 1** — `emptyStatesRenderWithStatusbarAndLegacyPrompts`
  SQLIntegrityConstraintViolation at `clearBankingFixtures:88`
  (`fk_employee_pay_type`). The other two tests pass (they never wipe).
- **GREEN** (class alone, same command): Tests run: 3, Failures: 0,
  Errors: 0, Skipped: 0 — BUILD SUCCESS.
- **Full suite** under lock (`flock -w 7200 /tmp/errs-tests.lock ./mvnw
  test`): **Tests run: 842, Failures: 0, Errors: 0, Skipped: 0** —
  BUILD SUCCESS (01:31 min). The 842 = the 841 fx-probe-vehicles baseline
  + the 1 test of the merged fx-portable-reports-populated lane; the
  baseline's single error (this queue item) is gone.
- Class-alone re-run discrimination: not needed — no error remained in the
  suite run (see PRE-EXISTING FAILURES).

## HANDOFF (out-of-domain findings)

1. **DEPLOYMENT.md §5 is stale**: it still says "NEVER run plain
   `./mvnw test`: `BackendApplicationTests` contacts a remote shared
   database (`shop_db_3`)". The test now pins the disposable
   `errs_db_2:33080` (DisposableOnly initializer verifying the TestEnv
   URL) and prior lanes run the full suite with plain `./mvnw test` under
   flock. Doc-line fix belongs to the integrator (shared file).
2. **Employee 10 (CHRIS) carries `last_name = "0"`** from the legacy
   import (a literal "0", not NULL) — employees/import-lane data quirk,
   observed while verifying the FK reference census; not touched here.
3. **No main-code change was owed**: migration 0024's FK is correct parity
   behaviour (legacy tblEmployees.PayTypeID resolves through tblPRPayType);
   the test side adapts. If a future lane adds further FK references into
   `pay_types`, the same null+restore pattern applies to its cleanup.

## PRE-EXISTING FAILURES

- Post-run DB state verified twice (after the GREEN class run and after
  the full suite): pay_types shop 363 = 11 rows (ids 1–11, import
  `created_at` timestamps preserved); employees with pay_type_id = 14,
  mapping 2×7 / 10×2 / 11×5 unchanged, all 14 resolving through the FK.
- The suite's single pre-existing error **was this queue item** (the
  driver's suite-verify finding; FX-CUSTOMER-PRICING and fx-probe-vehicles
  both documented it at 841 tests: 0 failures, 1 error). It is fixed here:
  the post-fix suite is 842 tests, 0 failures, **0 errors** — no
  additional failure required discrimination.