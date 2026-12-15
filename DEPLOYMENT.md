# ERRS Deployment & Operations

See [portable installation and offline MDB exchange](PORTABLE.md) for the default configuration.

Spring Boot 4.0.5 (Java 21) shop-management application replacing Autos2000
(legacy MS Access). Thymeleaf + htmx server-rendered UI, MariaDB storage,
PDFBox PDF generation, springdoc OpenAPI 3.1.

Companion docs: `CONVENTIONS.md` (module contract), `kb/08-implementation-spec.md`
in the autos2000 repo (business rules + acceptance criteria), `kb/11`/`kb/12`
(coverage + report matrices), `kb/03-db-schema-raw.sql` (schema source).

## 1. Components

| Component | Dev instance | Notes |
|---|---|---|
| App | `./mvnw spring-boot:run` → http://127.0.0.1:8090 | set `SPRING_PROFILES_ACTIVE=dev` for disposable MariaDB |
| Database | docker `errs-engine-db` (mariadb:11), host port **33080** → 3306 | DB `errs_db_2`, user `errs`/`errs` |
| OpenAPI | `/v3/api-docs` (JSON), `/swagger-ui/index.html` | snapshot: `docs/openapi.json` |
| Reports | `/reports` (index + per category), `/api/v1/reports/{id}` | 107 families / 263 legacy names |

## 2. Provisioning the database (disposable dev)

```bash
# 1. Container (anonymous volume; data does not survive volume removal)
docker run -d --name errs-engine-db -p 33080:3306 \
  -e MARIADB_ROOT_PASSWORD=root -e MARIADB_DATABASE=errs_db_2 \
  -e MARIADB_USER=errs -e MARIADB_PASSWORD=errs mariadb:11

# 2. Schema (1408 lines, from the autos2000 KB)
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < kb/03-db-schema-raw.sql

# 3. HIST historical data (optional; shop 363 "HIST snap20")
cd ~/git/autos2000
python3 tools/import_history.py <path-to-snap20.mdb> --shop-name "HIST snap20"

# 3b. HIST ledger repair (required after the HIST import)
cd ~/git/project-errs
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < src/main/resources/db/hist-ledger-repair-014.sql
# The legacy ledger carries structurally unbalanced GL postings (lines
# dropped at import by ck_journal_line_sides skips — "reported not
# repaired", tools/import_history.py). ERRS requires Dr=Cr on every posted
# entry; the repair demotes unbalanced posted entries to draft (reversible,
# entries preserved as the legacy-defect census). Expected for snap20:
# 167 entries demoted. See §8.

# 4. Auth migrations (user permissions + account shop scoping)
cd ~/git/project-errs
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < src/main/resources/db/auth-migration-001.sql
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < src/main/resources/db/auth-migration-002.sql
# Backfill shop_id for accounts created before migration 002 (the importer
# stamps it for new imports). For the HIST shop-363 import:
#   UPDATE shop_users SET shop_id = 363 WHERE shop_id IS NULL;
# Accounts with NULL shop_id cannot log in anywhere until assigned.

# 5. Reminders migration + legacy reminder import (optional)
#    tblReminders -> maintenance_plans, tblRemindersSet ->
#    maintenance_reminders, tblInternalReminders -> internal_reminders
#    (shop-scoped; standalone so the full HIST import need not re-run).
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < src/main/resources/db/reminders-migration-003.sql
cd ~/git/autos2000
python3 tools/import_reminders.py <path-to-snap20.mdb> --shop-id 363
# Expected for the HIST snapshot: +5 plans (1 legacy type skipped: no
# positive interval, ck_maintenance_has_interval), +11 instances, +6
# internal notes, +22 external_record_links.

# 6. Customer internal comments (migration 004 + one-off backfill)
#    Legacy tblCustomers.InternalComments (141/805 shop rows) previously
#    landed in customers.notes (undocumented mapping). Migration 004 adds
#    customers.internal_comments; the backfill sets it from the MDB export
#    (LF-normalized) and clears notes only where it still equals the legacy
#    value (ERRS-native note edits are preserved).
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < src/main/resources/db/customer-comments-migration-004.sql
cd ~/git/autos2000
python3 tools/backfill_customer_comments.py <path-to-snap20.mdb>
# Expected: linked=596 comments-set=141; on a fresh import notes-cleared=141.

# 7. Zip-code lookup (migration 005 + import)
#    Legacy tblZipCodes (141/146 non-empty rows) -> zip_codes (shop-scoped
#    city/state autofill lookup; System -> Zip Codes manager page).
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < src/main/resources/db/zip-codes-migration-005.sql
cd ~/git/autos2000
python3 tools/import_zipcodes.py <path-to-snap20.mdb> --shop-id 363
# Expected: +141 zip_codes, +141 external_record_links (5 empty legacy
# rows skipped, 0 duplicate zips).

# 8. Customer type/source (migration 006 + backfill)
#    Legacy tblCustomers.TypeID/SourceID -> customers.customer_type/
#    customer_source (cust-type/cust-source report grouping).
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < src/main/resources/db/customer-source-type-migration-006.sql
cd ~/git/autos2000
python3 tools/backfill_customer_source_type.py <path-to-snap20.mdb>
# Expected: linked=596 type-set=596 source-set=1 (Catalog).

# 9. Vehicle dropdown catalogs (migration 007 + import)
#    Legacy tblMakes/tblModels/tblEngines/tblVehicleTrans ->
#    vehicle_makes/models/engines/transmissions (shop-scoped reference
#    data; System -> Vehicle Catalog manager).
mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 < src/main/resources/db/vehicle-catalog-migration-007.sql
cd ~/git/autos2000
python3 tools/import_vehicle_catalog.py <path-to-snap20.mdb> --shop-id 363
# Expected: +228 makes, +490 models (576 legacy rows, case-insensitive
# dedup), +145 engines (146), +29 transmissions, +892 links.
```

The importer is self-verifying (per-table checksums, snapshot sha256 recorded,
resumable via `tools/import_history.state.json`). It writes exactly ONE shop;
NEVER point it at production. After (re)provisioning, shop 363 needs the
`INVENTORY` account (user id 1200) re-inserted if account fixtures are reset.

## 3. Configuration

Explicit development settings in `application-dev.properties` and the base configuration include

- `server.port=8090`, loopback-only `server.address=127.0.0.1`
- `spring.profiles.default=portable` — the default is the self-contained
  portable store (H2, `errs.shop-id=1`); `dev` is opt-in
  (`SPRING_PROFILES_ACTIVE=dev` or
  `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`) and uses the local
  disposable MySQL `127.0.0.1:33080/errs_db_2` with `errs.shop-id=363` (HIST
  import shop); `server` reads `ERRS_DB_URL`/`ERRS_DB_USER`/`ERRS_DB_PASSWORD`/
  `ERRS_SHOP_ID`.

Override per environment with standard Spring env vars
(`SPRING_DATASOURCE_URL`, `SPRING_PROFILES_ACTIVE`, `ERRS_SHOP_ID`, ...).
The app serves exactly one shop per instance (`errs.shop-id`); multi-shop
deployments run one instance per shop.

JDBC connections pin the DB session timezone to the JVM wall clock
(`connectionTimeZone=LOCAL&forceConnectionTimeZoneToSession=true` on the
`dev`/`app` profiles' URLs), so DB clock functions (`NOW()`, `CURRENT_DATE`)
agree with `LocalDate.now()`/`LocalDateTime.now()` — without it the UTC
server clock disagrees with the JVM between 19:00 and midnight local time
(daily closing, report date defaults). The host timezone is the single
business-clock authority; set the host TZ (and `ERRS_DB_URL` params) to the
shop's timezone in `server` deployments.

## 4. Profiles & security

- **`dev`** (opt-in): everything permitted, CSRF disabled. LOCAL USE ONLY.
  Explicit sign-in uses the same database-backed credential validation as
  `app`; POST `/login` is registered in both profiles. Failed credentials
  redirect to `/login?error`. Anonymous dev access remains intentional for
  disposable-database workflows; use `app` for enforced authentication.
- **`portable`** (default), **`server`** and **`app`** (any other profile,
  e.g. `SPRING_PROFILES_ACTIVE=app`) use
  `AppSecurityConfig` — form login at `/login` (rendered by
  `LoginController`), all requests authenticated except `/login`,
  `/setup`, `/public/**`, `/error`, static resources. Logout via
  `GET /logout` (the File → Exit menu item). The main menu `/` now also
  requires authentication. Successful login resumes the saved protected
  request when present, otherwise opens `/`. Login and setup use a shared
  responsive ERRS authentication stylesheet without menu or HTMX scripts.

Authentication is database-backed (`DbUserDetailsService` + `shop_users`),
replacing the former Boot in-memory user. Legacy parity and model:

- **Accounts**: `shop_users` (username globally unique, BCrypt
  `password_hash`, `active`, `employee_id`, `shop_id`). Legacy equivalent:
  `tblSecUsers` (SecUser + `SecPassoword`, plaintext — ERRS hashes with
  BCrypt; a deliberate security improvement, legacy plaintext credentials
  are NOT imported).
- **Shop isolation**: every account belongs to one shop
  (`shop_users.shop_id`, migration `auth-migration-002.sql`); login is
  only valid against an instance whose `errs.shop-id` matches. Accounts
  with NULL shop_id cannot log in until assigned (importer stamps the
  imported shop; existing deployments backfill per §2/deploy notes).
- **First-run bootstrap**: `/setup` is open only while no active account
  of the served shop has credentials set (`SetupController`); it creates
  the first admin (shop-scoped) and closes permanently once any account
  has credentials. Legacy shipped seeded credentials; ERRS imports none,
  so an administrator must set passwords for imported technician accounts
  via `/system/users` → Password.
- **Permissions** (legacy `tblSec` parity, module granularity):
  `shop_user_permissions` (migration `auth-migration-001.sql`) plus the
  `is_owner` flag (migration `auth-migration-011.sql`). An explicit owner
  is unrestricted; other accounts need allowed rows per module (first route
  segment) plus action grants (`module.edit`/`delete`/`close`/`reverse`) for
  financial writes, enforced by `PermissionInterceptor` (403).
  Legacy stored Access per user × menu-head × item (117 rows/user);
  ERRS menus are flat, so the head/item subdivision has no counterpart.
- **Administration**: `/system/users` — create (BCrypt-hashed),
  activate/deactivate, employee link, password set/reset, per-user module
  permissions. All mutations are shop-scoped.
- **Attribution**: legacy attributes transactions via the WO's
  `EmployeeID` (no user column exists in `tblWorkorders`); ERRS keeps
  `assigned_employee_id` on transactions and links accounts to employees
  (`shop_users.employee_id`), matching the legacy model.
- **Session**: Spring Security sessions; logout invalidates; failed logins
  are uniform (no account-existence disclosure) and WARN-logged with the
  specific reason for administrators.

Verified (2026-12-10, app-profile instances on shops 363 + 2 against
`errs_db_2`, 20-check curl suite + wrong-shop suite): unauthenticated
protected pages → 302 `/login`; wrong password → `/login?error`;
`/setup` creates first admin and closes; BCrypt login per account;
password reset; restricted user gets 403 on denied modules and 200 on
allowed ones; deactivated account denied at login; wrong-shop account
denied ("account not for shop N" logged); logout invalidates session.
Data-layer shop isolation (two instances): 0 overlapping customers;
cross-shop work order → 404.

Production hardening checklist:

```properties
# disable the API console in production (springdoc warns about this too)
springdoc.api-docs.enabled=false
springdoc.swagger-ui.enabled=false
```

Run the packaged jar:

```bash
./mvnw package -DskipTests
SPRING_PROFILES_ACTIVE=app \
SPRING_DATASOURCE_URL=jdbc:mysql://<host>:3306/errs_db \
SPRING_DATASOURCE_USERNAME=... SPRING_DATASOURCE_PASSWORD=... \
ERRS_SHOP_ID=<shopId> \
java -jar target/errs-*.jar
```

## 5. Tests

```bash
./mvnw -Dtest='Engine*Test' -DfailIfNoTests=false test
```

NEVER run plain `./mvnw test`: `BackendApplicationTests` contacts a remote
shared database (`shop_db_3`) and must not run from this environment.
Engine tests use fresh disposable shops on `errs_db_2` (random suffixes,
`TestEnv.newEngine()`); date-boundary assertions anchor to the DB clock
(`TestEnv.dbToday()`/`dbNow()`) because the MariaDB container runs UTC while
the host runs local time.

## 6. Backup & recovery

```bash
# Backup (logical, includes everything)
mysqldump -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2 | gzip > errs_db_2-$(date +%F).sql.gz

# Restore into a fresh container/DB
gunzip -c errs_db_2-<date>.sql.gz | \
  mysql -h 127.0.0.1 -P 33080 -uerrs -perrs errs_db_2
```

Recovery levels:

1. **Dump restore** — above; fastest, exact.
2. **Schema + HIST re-import** — schema from `kb/03-db-schema-raw.sql`,
   historical data via `tools/import_history.py` (checksums verify parity).
   Post-import engine-posted state (journal entries created after import) is
   NOT in the snapshot; re-import restores legacy data only.
3. **Volume-level** — `docker volume` snapshot of the mariadb data volume.

Recommended cadence: nightly `mysqldump` while any instance writes; the dev
instance against HIST is read-mostly and low-risk.

## 7. Reporting surface

- 107 `ReportFamily` beans, 119 unique report ids historically reduced to 107
  after dedupe; **263 legacy report names** registered (matrix `kb/12`).
- HTML preview/print: `/reports`, `/reports/{Category}`, `/reports/{id}`.
- JSON/CSV/PDF: `/api/v1/reports/{id}`, `/{id}/csv`, `/{id}/pdf`.
- Family registry with legacy-name map: `GET /api/v1/reports`.
- Validation: `EngineReportsHistValidationTest` (GL trial balance, AR balances,
  inventory on-hand, WO totals exact vs SQL on HIST); full `Engine*Test` suite.

## 8. Known limitations (documented gaps)

- `customers`, `vendors`, `parts`, `assets` are global (no `shop_id`);
  shop isolation flows through shop-scoped child tables (work_orders,
  invoices, customer_payments, vendor_bills, vendor_payments, stock_locations).
- Legacy `AirCond`/`DriveAxel` vehicle columns were not migrated; the
  vehicle-targeting air/axle filters match `assets.notes` free text.
- Purchase orders have no true `closed` status (maps to terminal `cancelled`);
  bill tax is always 0.
- Refunds/credits explicitly out of scope (kb/08 O7).
- 167 legacy-imbalanced journal entries were surfaced at import and are
  demoted to `draft` by `db/hist-ledger-repair-014.sql` (step 3b; posted→draft
  is reversible, lines preserved as the legacy-defect census). Re-run the
  repair after any fresh HIST import; imported ledger data otherwise keeps
  trial-balance detection tests red against dirty data.
- Authentication is database-backed (`shop_users`, BCrypt, shop-scoped —
  DEPLOYMENT.md §4). Imported legacy technician accounts have no
  credentials until an administrator sets them via `/system/users`;
  legacy plaintext passwords (`tblSecUsers`) are deliberately not
  imported. Permissions are module-granular (legacy `tblSec` is
  menu-head/item-granular); the difference is documented in §4.

## Hardening migration (011)

Stop the application and back up the database. Apply db/auth-migration-011.sql
exactly once using the normal migration process, before starting this revision.
Review the migrated owner accounts; fresh user accounts default to no access.
First setup never reopens. Recover an owner through a controlled offline
administrator procedure, not by exposing setup. Use explicit dev profile:
`./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`.

Tests require the dedicated local database on 127.0.0.1:33080. Create this marker
ONLY in the disposable test database:

```sql
CREATE TABLE errs_test_environment (marker VARCHAR(32) PRIMARY KEY);
INSERT INTO errs_test_environment VALUES ('DISPOSABLE');
```

Run engine tests after provisioning and applying all migrations. Never add
the marker to a live or shared database.


### Review and verification

Production first-time setup additionally requires a one-time operator-configured
`ERRS_SETUP_TOKEN` (choose a high-entropy random value; remove it after setup).
Development is explicitly loopback-only. Existing restricted users must be
granted financial action permissions (edit/delete/close/reverse) in addition to
module read access. Owner access bypasses these grants. The action classifier is
a preliminary guard; review each financial route, including service-layer calls,
before relying on it for a production authorization boundary.

Work Orders and Customers lists use the shared ListGrid: column filters,
debounced live search, pagination and checkbox bulk delete; All Open Tickets
adds work order / counter sale / estimate tabs. The earlier ListForm grid and
its bounded CSV export are superseded by this UI; report CSV/PDF export
(`/api/v1/reports/{id}/csv`, `/pdf`) is unchanged. Ticket lists deliberately
omit per-row totals; closed-WO lists show engine-computed totals. No
client-side accounting or filtering is introduced.

The branch needs compilation, migration and browser tests on the disposable
database. Use the existing engine suite and test both app and dev profiles.

Authenticated requests with writes through EngineDb.exec/insertReturnKey append an actor/operation event in the same transaction. Permission and account activation/employee changes also record before/after values. This is an initial transactional audit hook, not complete field-level coverage: direct JDBC writes and non-web clients still need explicit instrumentation. Give the production application INSERT/SELECT but not UPDATE/DELETE privileges on errs_audit_events.

### Company preferences (migration 012)

Apply `src/main/resources/db/company-preferences-migration-012.sql` to the **disposable/test database first**, using the same migration procedure as above. The migration is additive and idempotent; no screenshot values are seeded. Existing shop identity remains in `shops`. Company settings require this table; existing pages continue to read unset defaults if the table is absent. After validation apply it to the target deployment and rebuild/restart. Reference-only controls are stored, not executed; security, backup, ledger account mappings, external paths, and posting rules remain governed by deployment/engine configuration.

### Pricing profiles and matrices (migration 013)

Apply `src/main/resources/db/pricing-migration-013.sql` on the disposable database first. This creates only shop-scoped pricing configuration and decision tables, without rewriting imported prices or historical transactions. Configure levels, customer profiles and matrices at System → Pricing & Labor Rates. The unconfigured fallback is existing fixed retail level A. The example markup schedule is not seeded. Blank line price requests automatic pricing; entered prices are manual overrides. Automatic pricing requires migration 013 and explicit or uniquely identifiable acquisition cost/vendor. Existing explicit-price engine API callers continue to work. Do not enable a matrix until its rates have been approved. No retroactive repricing.

Vendor matrices normalize acquisition cost first. For example a $7.50 part with a 100% vendor adjustment has a $15.00 pricing basis; a 40% retail markup yields $21.00, with actual accounting cost still $7.50. Level, category and customer markups add on that normalized basis. Retail tier thresholds also use that basis. No automatic cross-vendor price matching is implied; configure vendor matrices explicitly. Fixed level mode disables only the level matrix; applicable scoped matrices still stack on cost. Manual/contract prices bypass the stack. Review existing matrix settings before deployment; newly resolved prices may be higher. No additional migration or existing line repricing is needed.
