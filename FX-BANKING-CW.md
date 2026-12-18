# FX-BANKING-CW.md — banking CW* family import (fx-import-banking-cw-family)

Queue item: Import the banking CW* family — unused-module scope decision
(coverage-audit HANDOFF, migration 0022 exists). Lane branch
`worker/fx-import-banking-cw-family`, cut from main `2b0e413`.

## CONFIRMED & FIXED

### 1. Legacy table inventory — verified against the live MDB

Probed `~/git/autos2000/autosdata_20260129_044001.mdb` read-only via
jackcess 4.0.7 (2026-12-17); every row dumped. Counts match
`kb/db-rowcounts.txt` (lines 12, 18–23) and the 0022 migration header
exactly; column lists/types match `kb/03-db-schema-raw.sql`
(tblCWBankAccounts :280-299, tblCWCheckWriter :300-316, tblCWPayees
:322, tblCWPreferences :327, tblCWTypeofAccount :337, tblCashDraw
:189-192).

| table | live rows | content (probed) |
|---|---|---|
| tblCWBankAccounts | 2 | `09895-07644` (Checking / Flint / Albany Ga, Starting Check Number 2082.0, statement 2000-03-05 / 1183.24) and `549` (CHECKING / FLINT, ABA 77878, full check-print identity, phone 2298885307). Type/bank-name casing differs between the two rows. |
| tblCWTypeofAccount | 24 | **12 unique values, each present exactly twice** (Beginning Balance, Check, Deposit, Service Charge, Interest, ATM, Returned Check, Wire Transfer, Withdrawal, Other Fees, Other Income, Error Correction). The repeat shape makes the F10 seen-set mandatory. |
| tblCWPayees | 2 | `Carquest`, `Transpower` — no repeats. |
| tblCWCheckWriter | 4 | all uncleared/void/unprinted: Trans 1 Service Charge 50.00 (Check Date **null**), Trans 2 Returned Check (Payee `"  "` blank), Trans 3 Check 500.00 John Spiker 2002-02-20, Trans 4 Check 0.00 (Payee null) 2002-03-20. All on account `09895-07644`. |
| tblCWFirstTime | 2 | single Boolean column, both `true` — a legacy one-shot UI flag, no ERRS counterpart table. |
| tblCWPreferences | 22 | letterhead history: 1× Emergency Road&Repair Service (2726 Lonesome Rd., Albany Ga. 31721, (229) 888-5307, default account 123456789), 19× "Jazz Designs" Reseda (`123 Street` suite 104 — demo-looking), 2× "Jazz Designs" Simi Valley (default account 09895-07644). No "current row" marker. |
| tblCashDraw | 0 | empty — nothing to import regardless of the scope decision. |

The coverage audit's "34 rows total" does not reconcile with its own
six-table list (live sum 2+4+2+2+22+24 = 56); 34 = the sum excluding
tblCWPreferences (22). See SUSPECTED.

### 2. Tables the banking module READS vs what the import fills

`net/errs/internal/banking/BankingService.java` queries (verified by
grep + read): `bank_accounts` (bankAccounts list/search :207-213,
bankAccount :236-243, saveBankAccount :305, statement update :846),
`bank_account_types` (accountTypes :376), `check_payees` (payees :700),
`check_transactions` (register :498, trans writes :601-644, stats
:801-821), `check_writer_prefs` (upsert :71, read :715),
`cash_drawer_days` (:1014-1060), `pay_types` (:1118-1232),
`deposit_links` (UNLINKED_RECEIPTS_SQL). The banking reports
(`internal/reports/banking/`: BankAccounts, CashDraw, CheckRegister,
Deposit) read the same tables through the service/families.

- **Filled by this lane**: `bank_accounts`, `bank_account_types`,
  `check_payees` — the three masters the module's dropdowns and account
  list read. After the owner's re-import, BankingBankAccountsReport
  lists the shop's two accounts and the payee/type dropdowns carry the
  legacy values.
- **Already filled**: `pay_types` — the 0024 lane's `payTypes()` block
  (tblPRPayType, 11 rows) landed it; untouched here.
- **Not filled (scope decision, RECOMMENDATION)**: `check_transactions`
  (tblCWCheckWriter), `check_writer_prefs` (tblCWPreferences),
  `cash_drawer_days` (tblCashDraw — 0 rows anyway).

### 3. Mappings written — `AutosImport.java`, commit `dbb6ae3`

Dedicated `banking(db)` block (called after `maintenance(db)`, before
the accounting carry-over), three sub-blocks:

- `tblCWTypeofAccount` → `bank_account_types` (type_name). F10
  case-folded seen-set on `uq_bank_account_type` (utf8mb4_unicode_ci):
  the snap20 24-row repeat shape collapses to the 12 unique values;
  blank stays in source (NOT NULL).
- `tblCWBankAccounts` → `bank_accounts`. F10 case-folded seen-set on
  `uq_bank_account_number`; blank account number or blank bank name
  (NOT NULL; the service's own requiredText pair) stays in source;
  optional text cells land trimmed-or-NULL (`textOrNull`, the
  BankingService emptyToNull rule); legacy `Starting Check Number`
  DOUBLE → BIGINT (whole checks; fraction truncates);
  `Last Bank Statement Date` → DATE part (`datePart`);
  `Last Bank Statement Balance` MONEY → DECIMAL(19,2) via
  `fitWidth(...,19,2,...)` (HALF_UP; a genuine Access Currency cell
  cannot overflow the integer part).
- `tblCWPayees` → `check_payees` (payee_name). F10 case-folded
  seen-set on `uq_check_payee`; blank stays in source.

All three targets carry a single AUTO_INCREMENT PK but land through
plain `exec()` (no ids needed — nothing resolves against them, no FKs
in the 0022 family). **No `external_record_links` entries** —
BankingService owns all three maintenance surfaces and their ids (the
pay_types / part_groups / labor_track_types precedent, documented in
the block javadoc). The three tables joined the `dedicated` set; the
scope-decision CW tables (tblCWCheckWriter / tblCWFirstTime /
tblCWPreferences / tblCashDraw) deliberately stay out of both the
TABLES list and the dedicated set, so the import census prints them as
"retained only in source" — the honest current state.

No migration needed: the 0022 schema already carries every target
table (dev-DB probe 2026-12-17: bank_accounts / bank_account_types /
check_payees exist, 0 rows). `db/portable-v1.sql` untouched.
`ImportController.SEED_TABLES` untouched — banking master data
imported from the shop MDB belongs in the import path; the wipe keeps
only SEED_TABLES, so Wipe & Import clears and refills the family.

### 4. Regression test — red → green

`src/test/java/net/errs/portable/AutosImportBankingCwTest.java`
(commit `dbb6ae3`), CLI portable-store path
(PortableStore.initialize + MigrationRunner.run +
AutosExchange.importSnapshot, shop 1) — same shape as
AutosImportLaborTypesTest. Self-contained `@TempDir` H2 store: no
shared-DB rows are created, so there is nothing to clean up in a
finally. Fixture mirrors the live MDB shape plus guard cases:

- types: the 12 live values + 2 exact repeats + 1 case variant
  (`interest`) + 1 blank → 12 land, 4 stay in source;
- accounts: the 2 live rows + 1 case-variant number repeat (`ACCT-B`
  vs `acct-b`) + blank-bank-name + blank-number → 3 land, 3 stay;
  field assertions pin DOUBLE→BIGINT (2082), DATE part (2000-03-05),
  MONEY→DECIMAL(19,2) (1183.24), null-stays-null;
- payees: 2 live + exact repeat + case variant + blank → 2 land;
- scope tables present in the fixture (check-writer stubs, first-time
  flags, preferences row, empty cash-draw) → `check_transactions`,
  `check_writer_prefs`, `cash_drawer_days` all asserted 0;
- `external_record_links` asserted empty for the three CW tables.

RED: run with the test only (no mappings) — failed at the first
assertion, `bank_account_types` expected 12 but was 0, census printed
the whole family "retained only in source". GREEN after the
`banking()` block: 1/1 (census: tblCWTypeofAccount 12 mapped/4
retained, tblCWBankAccounts 3/3, tblCWPayees 2/3).

`H2GridSqlCompatTest` NOT extended: no new shared production SQL is
introduced — the import SQL is plain dialect-neutral `INSERT ...
VALUES(?)` through EngineDb.exec, the real 0022 DDL is already pinned
by `bankingSqlExecutesOnH2`, and the new test exercises the real
MigrationRunner + import against the H2 portable store.

### 5. Suite result

Full suite under the lock (`flock -w 7200 /tmp/errs-tests.lock
./mvnw test`), 2026-12-17: **872 tests, 2 failures + 3 errors**. All
five reproduce identically at base `2b0e413` (verified by running the
three classes in a detached worktree at the base commit, same lock) —
pre-existing, none caused by this lane:

1. `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142` —
   known pre-existing (flagged in the wo-edit lane report, db2146f).
2. `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`
   — time-of-day clock-divergence failure: the test plants a Cash
   receipt with `NOW(6)` and a drawer day with `TestEnv.dbToday()`,
   and the report sums `DATE(p.received_at) = d.cash_date`; at host
   22:40 EST the container-UTC date has rolled a day ahead, so the
   planted receipt falls outside the day bucket (the DEPLOYMENT §3
   19:00–midnight divergence window). Reproduced at base; my lane
   writes nothing to the dev DB (probe: banking tables 0 rows).
3–5. `EngineReportsCustomerSelectorTest` × 3 —
   "Customer population exceeds 10000 rows": the shared dev DB's
   GLOBAL `customers` table (DEPLOYMENT §8: no shop_id) has grown to
   13,226 rows (probed), past the report selector's 10k cap.
   Environmental; the wo-edit lane saw 2 of these caps, the third
   joined as the population grew.

### 6. No retro-fill

Importer changes never retro-fill an existing shop (CONVENTIONS.md):
the dev DB probe (2026-12-17) shows bank_accounts / bank_account_types /
check_payees at 0 rows. **The banking CW* family stays empty until the
owner re-runs Wipe & Import** with the legacy MDB; it then lands
2 accounts, 12 account types, 2 payees (scope-decision tables per
RECOMMENDATION).

## RECOMMENDATION — check-writer / first-time / preference scope (Jesse's call)

Per the mission these are "unused module" candidates; the import
implements only the uncontroversial parity (payees + bank accounts +
account types) above. The decision evidence:

1. **tblCWCheckWriter → check_transactions (4 rows): recommend DO NOT
   import.** The 4 stub rows are 2001–2002 vintage (latest Check Date
   2002-03-20), all uncleared, and stub-grade: one has a null Check
   Date (ERRS `check_date` is NOT NULL — the row would stay in source
   anyway), one has a blank payee, one carries 0.00 amounts. The 0022
   header's own notes: "an INDEPENDENT manual check ledger … ERRS
   posts no journal rows from it (the engine journal stays the only
   money path)" and kb/08 §8.2 [V]: no WO/AR/AP posting ever linked to
   the table. Importing 24-year-old uncleared stubs would mix dead
   history into the owner's live CheckRegister/check-print surface.
   The CheckRegister report simply starts empty and the owner enters
   current checks. If Jesse decides the shop DID use the register and
   wants continuity, the mapping is small (resolve Account Number →
   bank_accounts.account_number through an ids map the banking() block
   would need to keep; the null-date row stays in source) — no journal
   side effects either way.
2. **tblCWFirstTime (2 rows): recommend DROP — nothing to build.**
   A single-Boolean-column table (`First Time`), both rows `true`: a
   legacy one-shot "don't show this again" UI flag for the check-writer
   first-run dialog, not data. ERRS has no counterpart and needs none.
3. **tblCWPreferences → check_writer_prefs (22 rows): recommend import
   ONE row only if Jesse confirms which letterhead is the shop's.**
   `check_writer_prefs` is UNIQUE(shop_id) — one row per shop — while
   the legacy table is a 22-row history with no "current" marker: 19×
   "Jazz Designs / 123 Street, Reseda" (demo-looking), 2× "Jazz
   Designs / Simi Valley" (default account 09895-07644, the imported
   Flint account), 1× "Emergency Road&Repair Service / 2726 Lonesome
   Rd., Albany Ga." whose phone (229) 888-5307 matches the bank
   account row's Phone 2298885307 — suggestive that Emergency
   Road&Repair is the real letterhead and the Jazz Designs rows are
   demo data, but the Simi Valley rows' default-account match cuts the
   other way. Row order is not a reliable recency signal in Access.
   The 0022 header calls the table "check-print letterhead + Default
   Bank Account Number (frmCheckPrintDialog letterhead)". BankingService
   already owns the prefs upsert, so the owner can correct the
   letterhead in the UI after import — a wrong pick is recoverable,
   which is why this is a RECOMMENDATION rather than a build.
4. **tblCashDraw → cash_drawer_days (0 rows): moot.** Nothing to
   import; the CashDraw report computes on the fly from
   cash_drawer_days + engine receipt tenders (0022 header).

## CONFIRMED, NOT FIXED

- **tblCWCheckWriter / tblCWFirstTime / tblCWPreferences / tblCashDraw
  not imported** — scope decision (mission item 3), RECOMMENDATION
  above. They print "retained only in source" in the import census.
- **Dev-DB banking tables remain empty** — no retro-fill
  (CONVENTIONS.md); the family fills on the owner's next Wipe & Import.
- **The five pre-existing suite failures** (section 5) — reproduced at
  base `2b0e413`; not this lane's to fix (BankingReportsTest and the
  banking reports are outside my domain; the customer-selector cap is
  environmental).
- **tblCWStub** — the 0022 header notes it as a runtime temp table; it
  does not exist in the live MDB (probed). Nothing to do.

## SUSPECTED

- **The audit's "34 rows total" figure**: live census is 56 rows across
  the six listed tables (+0 cash-draw); 34 equals the sum excluding
  tblCWPreferences (22). Likely the audit counted the family without
  the preferences history. Unconfirmed — the coverage-audit HANDOFF
  document itself would settle it.
- **"Jazz Designs" rows in tblCWPreferences are demo data**: the
  letterhead (`123 Street`, suite 104, Reseda) is placeholder-shaped
  and fills 20 of 22 rows; the Emergency Road&Repair phone matching
  the bank-account row's phone suggests the real letterhead.
  Unconfirmed — only Jesse/shop history knows. Affects RECOMMENDATION
  3's row pick.
- **BankingReportsTest:169 root cause**: characterized as the
  UTC/host date-divergence window (planted `NOW(6)` receipt vs
  `dbToday()` day row vs the report's `DATE(received_at) = cash_date`
  bucket) failing between 19:00 and midnight host time. The mechanism
  is inferred from the failure mode + DEPLOYMENT §3; confirming would
  mean re-running the class when host and DB clocks agree on the date
  (expected pass) or pinning both test clocks to one source (a test
  fix outside my domain).

## HANDOFF

- **No banking-service change was needed** for the import: BankingService
  reads exactly the tables the import now fills (bank_accounts /
  bank_account_types / check_payees), and its maintenance surfaces
  (saveBankAccount / saveAccountType / savePayee / prefs upsert) write
  the same columns. BankingPageController / BankingService / reports /
  templates untouched (forbidden domain — and none required).
- **If Jesse approves the check-writer import** (RECOMMENDATION 1):
  extend `AutosImport.banking()` with a check_transactions block — it
  needs an account-number → bank_account_id map (the current block
  keeps none, nothing resolved against the accounts), the
  `check_date`-null row stays in source, blank payees land NULL. No
  journal side effects (0022 header: the engine journal stays the only
  money path).
- **If Jesse approves the preferences import** (RECOMMENDATION 3):
  one row per shop (uq_check_writer_prefs); the letterhead pick is the
  product decision; the BankingService prefs upsert lets the owner
  correct it in the UI afterwards.
- **EngineReportsCustomerSelectorTest's 10k cap** will keep firing
  while the shared dev DB's global `customers` table exceeds 10,000
  rows (13,226 at probe time) — an environment/integrator decision
  (test-fixture hygiene, per-shop scoping of the report population, or
  a cap review), unrelated to the import.
- **WoStatusDisplayTest.openWoGridRendersLegacyStatusWording** and
  **BankingReportsTest:169** are pre-existing base failures carried
  forward (the wo-edit lane report db2146f already flagged openWoGrid;
  BankingReportsTest's clock-divergence mechanism is in SUSPECTED).
- **SEED_TABLES / wipe flow verified**: banking tables are not in
  `ImportController.SEED_TABLES`, so Wipe & Import clears them and the
  import refills them from the MDB — the intended flow for shop master
  data imported from the shop MDB.
