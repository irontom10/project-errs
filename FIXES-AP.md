# FIXES-AP — QA round 6 (worker/ap-system)

Branch `worker/ap-system`, base `224014b` (lists-r3/QA-7 state). 14 fix
commits below plus this report as the final commit — 15 local commits,
none pushed. Scope: AP bill detail/lines/payments, inventory
adjustments, parts categories and labor codes/tracks/prices, the
migration-0016 import-support verification on `errs_db_2`, and the
import-path defects that verification exposed.

Method: live read+write battery (70 probes against the dev instance on
8093 / `errs_db_2` shop 363), red-green tests per fix, and a live
wipe-import of the real 188 MB legacy MDB
(`autosdata_20260129_044001.mdb`). Battery fixtures were cleaned
afterwards (residue 0).

## CONFIRMED & FIXED

### AP entry widths, binding and error classes (QA F4, F8/F9)

- `c1ba035` fix(ap): entry width caps for bill/payment fields.
  `Money.fitWidth(BigDecimal, precision, scale, field)` rejects
  over-width entries as Validation: invoice number 100, line
  description 500, payment method 30, payment reference 105;
  quantity 18,4 / cost 19,4 / amount 19,2; plus the line-total
  product check. The reference cap is 105, not the column's 150:
  the derived journal key `"VENDOR-PAYMENT-" + ref` must fit
  `journal_entries.source_reference` VARCHAR(120) (15 + 105).
  Exactly-at-width accepted (QA-3 contract); overflow is Validation,
  never a database Invariant.
- `9c91dcb` fix(engine,ap): over-allocation ceiling is Validation,
  not Invariant — a caller error, same class as `7bd63f7`. The
  AR-side ceiling was deliberately left untouched (see SUSPECTED).
- `291641f` test(ap): payment isolation expectations follow the
  ceiling reclass — the full suite caught that
  `EnginePaymentIsolationTest` still pinned Invariant for AP
  over-allocation (its loop exercises both sides). Side-dependent
  expectation; the isolation contract is unchanged.
- `40ecdb4` fix(ap): bill form row binding — the widest-list loop
  and null-safe `at()` no longer drop or mis-bind rows when the
  posted lists differ in length; payment amount parsed with
  `Money.parse`. New `ApBillFormBindingTest` (3 tests).
- `7fb2543` fix(ap): dropped the dead primary-key model title on
  the bill detail page (legacy parity: the PK is not a display
  column).

### Categories, codes, adjustments (QA F4)

- `73c5eca` fix(parts): part category code 100 / name 150 caps.
- `e6ce700` fix(labor): labor code 50 / title 200 / track 50+50
  caps; hours 10,3 and rate 19,4 fitWidth.
- `07630bb` fix(inventory): adjustment delta 18,4 fitWidth.

### Import support (live verification + defects it exposed)

The import-support check is a live wipe-import with the real legacy
MDB, not a dry probe. Eight attempts were needed; the seven failures
were each a distinct cause (six code fixes, one container setting):

- `07fedea` fix(web): multipart limits (2 GB file / 2050 MB request)
  moved from `application-portable.properties` to base
  `application.properties` — every profile serves the legacy MDB
  (attempt 1: HTTP 413).
- `ce24ae5` fix(portable): import `vendor_code` from the source
  `VendorID`, not `LookupCode` (attempt 2: `Duplicate entry 'PARTS'
  for key 'uq_vendor_code'` — LookupCode is a category tag repeated
  across the data: 236×"PARTS", 57×"Part's", 38×"parts" among 451
  vendors). kb/13 and the reference tool (`tools/import_history.py`)
  treat LookupCode as having no ERRS column; the Java port had
  diverged. Pinned by `EnginePortableTest` (two vendors sharing one
  LookupCode).
- `3f681f7` feat(system): migration 0017 — `work_orders.legacy_status`
  / `legacy_type` (attempt 3: `Unknown column 'legacy_status'`).
  `errs_db_2` was created from the legacy raw schema and predates the
  portable baseline, which carries both columns inline. Additive
  column probe; the H2 baseline records the version without re-running.
- `3333366` fix(portable): import skips zero-quantity work order
  parts (attempt 4: `ck_wo_part_quantity` failed — 17 legacy rows
  carry Quantity 0 or −1; ten zeros violate `quantity <> 0`). The
  reference import skips null/zero rows (they stay in source) and
  keeps negatives (returns). Skip happens before the line counter,
  so retained rows keep contiguous line numbers.
- `802ea73` feat(system): migration 0018 — widen
  `mdb_source.original` BLOB → LONGBLOB (attempt 6:
  `Data too long for column 'original'` — MySQL BLOB caps at
  65,535 bytes, the real MDB is 188 MB). H2's BLOB is unbounded and
  MODE=MySQL parses the same MODIFY; an empty marker table
  (`_mig_0018_wide_source`) is the effect probe, since the column
  type alone is not probeable.
- `05afb96` fix(portable): fingerprint ORDER BY arity (attempt 7:
  `Unknown column '2' in 'ORDER BY'` — MariaDB rejects positional
  ordinals beyond the select-list width; `errs_db_2` carries
  single-column marker tables — `errs_test_environment`,
  `_mig_0018_wide_source` — that H2 absorbs). Width probed via
  `WHERE 1=0` metadata; `ORDER BY 1,2` only when the width allows.
  Pinned red-green on the disposable MariaDB by
  `AutosExchangeFingerprintCompatTest`, the MariaDB-side counterpart
  of `H2GridSqlCompatTest`.

Attempt 5 (packet size) needed no code fix: the dev MariaDB
container's `max_allowed_packet` was raised to 512 MB (SET GLOBAL +
`/etc/mysql/conf.d/zz-max-allowed-packet.cnf` inside the container).

### Verification

- Live battery re-run after the fixes: 70 probes, **0 mismatches**
  (initial run: 12 expected-status mismatches).
- Live wipe-import attempt 8: **HTTP 200**, "Import complete.
  Historical projections are in the shop; balances, inventory and
  accounting were not reconciled." Audit trail: `DB_WIPE` (72
  business tables, backup-first) then `DB_IMPORT` (committed).
- Import counts vs the legacy MDB (`external_record_links`,
  import-only marker): customers 596/596, assets 2242/2242,
  employees 14/14, vendors 451/451, parts 11438/11438 exact;
  work order labor 19681 (−7 orphan skips) and work order parts
  35591 (−83 = 10 zero-quantity + 73 orphan skips) — exactly the
  documented skip classes. `vendor_code` values are legacy
  VendorID strings ("00", "0000393", …), all distinct.
  `external_systems` id=1 `autos2000` (the wipe cleared the prior
  id=1 collision), `mdb_baseline` 77 rows, `mdb_source` 1 row
  (LONGBLOB).
- Migrations 0017/0018 converge on both dialects: applied for real
  on `errs_db_2` (MariaDB), recorded-not-rerun on the H2 baseline
  (`MigrationRunnerTest`, 9 tests).
- Test coverage added/updated this round: `ApBillFormBindingTest`
  (3), `EngineApTest` width + reclassification, `EngineArApTest`,
  `EnginePaymentIsolationTest` (4), `EngineInventoryTest.oversizeDeltaIs400`,
  `CategoryGridTest`, `LaborCodesGridTest`, `LaborTrackGridTest`,
  `EnginePortableTest`
  (9: vendor code + zero-quantity skip), `MigrationRunnerTest` (9),
  `DataUtilityControllerTest` (11),
  `AutosExchangeFingerprintCompatTest` (1).
- Full locked suite (`flock -w 7200 /tmp/errs-tests.lock ./mvnw
  test`): **478/478 green**, EXIT 0 — run 2. Run 1 caught the one
  stale expectation fixed in `291641f`.

## CONFIRMED-NOT-FIXED

- **Wipe-import is not atomic across the wipe/import boundary.**
  `DataUtilityController.wipeImport` commits the wipe in its own
  transaction, then runs the import in a second one; every failed
  import that reached the controller (attempts 2–7, six times
  observed) left the shop wiped with the import rolled back.
  Mitigation is solid — backup is
  written and verified before the first DELETE, and both `DB_WIPE`
  and `DB_IMPORT` are audited — but a failed import still costs the
  shop its data until the operator restores the dump. Not fixed
  here: the transaction split is worker/dbutil's module design
  (backup-first, fail-closed wipe), out of this round's scope.

## SUSPECTED

- **AR payment reference has no width cap either.** The AR-side
  journal key derivation carries the same `source_reference`
  VARCHAR(120) constraint; the AP side is now capped (105, `c1ba035`)
  but AR was out of scope. Same defect class, one module over.
- **AR over-allocation ceiling is still an Invariant.** `9c91dcb`
  reclassified the AP side as Validation; `EngineArApTest` still
  expects Invariant for the AR ceiling. Deliberately untouched this
  round, but the two sides now disagree on error class for the same
  caller error.
- **`errs_db_2` is shared by every worktree's test suite.**
  `TestEnv` hard-codes the disposable MariaDB, so parallel rounds
  leave fixture residue in it (observed this round: 676 vendor rows
  from a concurrent pricing/vehicles suite run, written between the
  verified import and the report). Coexistence is safe — fixtures
  are suffix-randomized and unique-key-clean against the imported
  legacy data — but a "clean" dev DB can only be guaranteed by a
  dedicated test database or per-suite cleanup.

## HANDOFF

- `errs_db_2` now holds the imported legacy shop (451 vendors, 596
  customers, 11438 parts, 14413+ work orders) plus parallel-suite
  fixture residue. This is the sane end state for the import-support
  check; the next migration number is **0019**.
- Dev instance (8093): the keepalive loop (PID 595522) and the app
  were shut down externally at 11:51:36 — gracefully, not by this
  round; the import verification was already complete (audit +
  counts above). Port 8090 was never touched.
- MariaDB dev container: `max_allowed_packet=512M` was set with
  `SET GLOBAL` and persisted via
  `/etc/mysql/conf.d/zz-max-allowed-packet.cnf` **inside the
  container** — that file does not survive container recreation;
  re-apply if the container is rebuilt (the 188 MB MDB needs it).
- `backups/` (untracked): every wipe writes a full `mysqldump` there.
  Pruned to the latest (`errs_db_2-20261216-112514.sql`, the
  pre-final-wipe dump; 9.7 MB). The directory is not gitignored —
  worth a one-liner in the dbutil round.
- Battery scripts and results: `/tmp/qa-ap/battery.py`,
  `battery.json`, `fixtures.json` (70 probes, 0 mismatches after
  fixes); import-attempt HTML/logs in the same directory.

## PRE-EXISTING FAILURES

- Baseline at QA-7: 464/464 green. This round: 478/478 green —
  the 464 baseline plus 14 tests added or expanded by this round
  (form binding, portable import skips, migration convergence,
  fingerprint dialect compat, width-cap expectations). No
  pre-existing failures observed.
- `EngineJournalTest` flake class (known from prior rounds): did
  not surface in either of this round's full runs.