# FIXES-DBUTIL — Data Utilities rework (worker/dbutil)

Branch `worker/dbutil`, base `main` a6416b7. Two commits:

- `607a3b5 feat(system): catalog-aware emptyShop + shopId import overload (dbutil)`
- `3551b47 feat(system): data utility controller with import + fail-closed wipe (dbutil)`

Local only — nothing pushed, merged or rebased.

## IMPLEMENTED

### Increment 1 (607a3b5)

- `ImportController`: extracted the seed-table set as `SEED_TABLES`
  (shops, stock_locations, ledger_accounts, schema_migrations,
  shop_users, shop_user_permissions, errs_audit_events, zip_codes,
  shop_preferences); `emptyShop()` is now catalog-aware via a new
  `currentSchema(Connection)` (H2 → `getSchema()`, MySQL/MariaDB →
  `getCatalog()`) instead of the previous H2-hardcoded schema name;
  the information_schema query is parameterized. Portable-only profile
  gating untouched.
- `AutosExchange.importSnapshot(...)` overload chain with an explicit
  `long shopId` (existing overloads delegate with shopId=1);
  `AutosImport` takes the shop id; `work_orders` rows are stamped with
  the served shop id; `fingerprints()` is catalog-aware.

### Increment 2 (3551b47)

- `net.errs.portable.DataUtilityController` (no profile restriction, so
  dev and app instances serve the same page; lives in `net.errs.portable`
  because the importer is package-private there):
  - `POST /system/data-utilities/import` — owner gate
    (`allowedModules == null`, same semantics as the setup
    ImportController), `.mdb` validation identical to ImportController
    (nonempty file, suffix check), `customerNames` restricted to
    company|person, import-support pre-flight (see HANDOFF), plain
    import refused with 409 on a populated shop ("use Wipe & Import"),
    `MigrationRunner.run` + `AutosExchange.importSnapshot` stamped with
    the served shop id, `DB_IMPORT` audit row, redirect with
    `?tab=import&imported=1`.
  - `POST /system/data-utilities/wipe-import` — owner + confirmation
    checkbox + exact typed token `WIPE` (mismatch or missing checkbox →
    400 `ErrsException.Validation`, nothing happens); import support is
    proven BEFORE any destructive statement; then backup, wipe, import;
    both `DB_WIPE` and `DB_IMPORT` audit rows; redirect carries
    `imported=1&wiped=1&backup=...`.
  - `POST /system/data-utilities/wipe` — owner + checkbox + token;
    **backup-first, fail closed**: H2 → `SCRIPT TO` snapshot,
    MySQL/MariaDB → `mysqldump --single-transaction` (password via the
    `MYSQL_PWD` environment variable, never on the command line;
    host/port/database parsed at runtime from the datasource URL — no
    new config keys); if no backup can be produced the wipe is refused
    with data intact. The wipe deletes every business row (all BASE
    TABLEs except `SEED_TABLES`, names validated against an identifier
    rule before interpolation) in one `EngineDb.inTx` with referential
    integrity toggled off, and writes the `DB_WIPE` audit row — carrying
    the backup path — inside the same transaction. Identity counters
    reset after commit (H2 `ALTER COLUMN ... RESTART WITH 1` via
    `IS_AUTOINCREMENT` metadata; MySQL `AUTO_INCREMENT = 1`); individual
    reset failures are collected and reported via `&counters=warn`,
    never silent. Post-wipe `ImportController.emptyShop()` is true
    (asserted by tests).
  - Error contract per `GlobalExceptionHandler`: Validation → 400,
    State → 409, non-owner/anonymous → 403 `ResponseStatusException`.
- `SystemPageController.dataUtilities()` now renders the tabbed page
  (`utilities` / `import` / `wipe`, unknown tab falls back to
  `utilities`) with an `owner` flag; the two legacy links (Database
  Information, Interface Export History) moved into the Utilities tab.
- `templates/internal/pages/system/data-utilities.html` — A2K
  `system-tabs` pattern copied from `settings.html`; existing classes
  only (`system-tabs`, `a2k-window`, `a2k-titlebar`, `a2k-btn`,
  `a2k-input`, `a2k-link`, `system-settings-heading`); every form uses
  `th:action` so `_csrf` renders when CSRF is on (app profile);
  destructive panels are plain, unambiguous, no animations.
- `DataUtilityControllerTest` — 11 tests, isolated file-based H2 only
  (never the dev MySQL database), Jackcess fixture MDBs, per-test
  `@TempDir`:
  wipe contract (seeds kept, business rows gone, `emptyShop` true),
  identity-counter reset, backup-impossibility refusal (data intact),
  owner gate 403 (anonymous + clerk), token mismatch/missing 400 with
  no backup taken, populated-shop import refusal 409 (no duplication),
  upload validation (suffix/empty/customerNames), missing-import-table
  refusal before anything changes, wipe-import end-to-end (person
  reading, preferences, both audit actions, one backup), unsupported
  database refused BEFORE the wipe, served-shop id stamping
  (work_orders + preferences land under shop 2).

### Verification note

The first draft of the wipe had the referential-integrity toggle
boolean inverted at both call sites (integrity stayed ON, so
`DELETE FROM assets` failed on `fk_wo_asset`). The H2-only test
contract caught it before commit; the fix is part of 3551b47. The dev
MySQL database was never touched: all wipe/import testing ran against
isolated H2 instances, and the live dev-instance checks were
read-only or refused at the owner gate.

## NOT IMPLEMENTED

- A migration creating `mdb_source` / `mdb_baseline` / `mdb_work_totals`
  (and resolving the `external_systems` ledger row) for MySQL
  deployments — `db/*.sql`, `pom.xml` and `application*.properties`
  are outside this domain. Until the integrator adds them, imports on
  MySQL instances are refused by `requireImportSupport` with a clear
  message; nothing is changed.
- Backup browsing from the page: the backup path is returned in the
  redirect parameter and stored in the `DB_WIPE` audit row, but the
  page does not list backup files.
- No dev-profile CSRF: dev has CSRF disabled (loopback-only); forms are
  nonetheless CSRF-ready (`th:action`), so the app profile renders the
  hidden `_csrf` field with no template change.

## SUSPECTED

- The wipe commits the deletes before resetting identity counters; a
  crash in between leaves rows deleted with counters unreset (surfaced
  as `&counters=warn` on the next page load, never silent).
- H2 `SCRIPT TO` and `mysqldump` snapshot the whole database, not just
  the served shop. Fine as a restore point; larger than the shop data
  on multi-shop deployments.
- On MySQL, `SET FOREIGN_KEY_CHECKS=0` is session-scoped; a mid-wipe
  connection loss rolls the whole transaction back (safe direction).
- `wipeImport` stages the uploaded .mdb in the system temp directory
  (`Files.createTempFile`) and deletes it in a `finally`; a JVM crash
  between staging and deletion can leave an `.mdb` fragment in temp.
  Same pattern as the setup ImportController.

## HANDOFF (out-of-domain findings)

- `errs_db_2` (dev MySQL, shop 363) lacks `mdb_source`,
  `mdb_baseline`, `mdb_work_totals` — it predates the portable
  baseline. The integrator must add a migration for these plus the
  `external_systems` ledger row before enabling imports there; until
  then `requireImportSupport` refuses with "This deployment lacks the
  Autos2000 import table ...".
- `errs_db_2.external_systems` already contains an `id=1` row
  (`autos2000-snap20`). Whoever adds the import migration must decide
  whether to reuse or replace that row — the importer's ledger writes
  may collide with it.
- `ImportController` remains portable-profile-only by design; this
  branch deliberately did not change its gating.
- The only owner on errs_db_2 shop 363 is `irontom10` (user_id 20);
  Jesse's wipe/import access depends on that account.

## PRE-EXISTING TEST FAILURES

None observed. Full suite under the test lock:
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test` → **445 tests,
0 failures, 0 errors, BUILD SUCCESS**, including
`BackendApplicationTests` (the previously suspected remote
`shop_db_3` dependency did not fail on this host).

## Live verification (dev instance, port 8092 only)

- `GET /system/data-utilities` (+ `?tab=import`, `?tab=wipe`,
  `?tab=bogus` fallback) → 200; tabs render; non-owner notices shown.
- `POST /system/data-utilities/{import,wipe-import,wipe}` anonymous →
  403 on all three (dev permitAll → `AuthUser` null → owner gate).
  Refused before any database access; errs_db_2 untouched.
- Dev CSRF is off, so the POSTs reached the controller and were
  rejected there; in the app profile the same forms carry `_csrf`.