# FX-GL-GROUPING — GL report-grouping coverage audit (queue item fx-gl-report-grouping)

Lane: fx-gl-report-grouping · branch `worker/fx-gl-report-grouping` · 2026-12-17
Scope: disposition of the two coverage-audit clusters — (a) `tblGLTransactionsArchive`
(342) content-less stubs; (b) `tblGLPreferences` (684) / `tblGLReportGroups` (13) /
`tblGLReportList` (13) / `tblGLChartofAccountTypes` (6) report-grouping + preferences
cluster. **Decision lane**: schema + report-surface questions are Jesse's; this report
proposes, he decides. Nothing registered, nothing implemented (see IMPLEMENTED).

Live census source: `~/git/autos2000/autosdata_20260129_044001.mdb` (shop 363 carryover,
196 MB), Jackcess 4.0.7 read-only jshell probes (see TESTS). Dev DB
(`errs-engine-db`/`errs_db_2`) queried read-only.

---

## CENSUS (live MDB, 2026-12-17)

Row counts confirm the corpus census (`kb/db-rowcounts.txt`) exactly.

| table | rows | grain / shape |
|---|---:|---|
| tblGLTransactionsArchive | 342 | **content-less stubs** (below) |
| tblGLPreferences | 684 | **684 identical empty rows** (below) |
| tblGLReportGroups | 13 | one row per (Account Type, Group Type) named group |
| tblGLReportList | 13 | one row per legacy report in the picker catalog |
| tblGLChartofAccountTypes | 6 | account-type lookup (1 junk row) |
| tblGLChartofAccounts (context) | 80 | COA; all rows carry Group Type/Sequence |
| tblGLTransactions (context) | 111,511 | live journal; 24,744 distinct GL IDs |

### (a) tblGLTransactionsArchive — 342 stub rows, zero content

Columns: Transaction ID (LONG), GL ID (TEXT), Date Time Stamp, Account ID (LONG),
GLDate, Debit (MONEY), Credit (MONEY), Source (TEXT), Operation (TEXT).

Live shape — every row identical in emptiness:

- GL ID: **null in 342/342** (no blanks, no values; distinct GL IDs = 0)
- Debit = 0.0000 in 342/342; Credit = 0.0000 in 342/342 (any-nonzero-amount = 0)
- Account ID = **0** in 342/342
- Date Time Stamp null 342/342; GLDate null 342/342; Source null 342/342;
  Operation null 342/342
- Transaction ID is the **only populated field**: sequential 1..342, 342 distinct
  (auto-number artifact)

Overlap with the live journal: archive TxIds 1..342 collide with 285/342 main-table
Transaction IDs (main also numbers from 1 — auto-number collision, **not** archived
content); GL ID overlap with main = 0 (archive carries no GL IDs at all). The table
was never used to archive anything.

### (b1) tblGLPreferences — 684 rows, all empty; grain = append artifact

Columns: Company Name, Slogan, Street, Suite, City State Zip Code, Phone Number,
Fax Number, Fed Tax ID, Reg (all TEXT) + Maximize on 640 (BOOLEAN NOT NULL).
**No ID column.**

Live grain: distinct full-row signatures = **1** — all 684 rows are byte-identical.
Every text column is null in 684/684; the only populated column is
`Maximize on 640 = false` (the NOT NULL default). This is **not** one row per
anything meaningful: it is 684 appends of an empty default row (the legacy app's
save/open path evidently inserted a blank prefs row repeatedly over the shop's
lifetime). **There is no letterhead data in this table** — zero Company Name, zero
address, zero phone, zero Fed Tax ID values anywhere in the 684 rows.

Consequence for the kb/13 privacy exclusion (`tblGLPreferences.Fed Tax ID` — "table
not imported"): moot. The column is null in every row; there was never a Fed Tax ID
to exclude.

### (b2) tblGLReportGroups — 13 rows, the shop's real grouping config

Columns: ID (LONG), Account Type (DOUBLE), Group Type (TEXT 1), Group Name (TEXT 50).
Complete dump (verbatim, including the shop's typo):

| ID | Account Type | Group Type | Group Name |
|---:|---:|:--:|---|
| 1 | 1 (Asset) | A | Current Assets |
| 2 | 1 | B | Other Assets |
| 3 | 1 | C | Fixed Assets |
| 4 | 2 (Liability) | A | Current Liabilties *(sic)* |
| 5 | 2 | B | Long-Term Liabilities |
| 6 | 2 | C | Payroll Liabilities |
| 17 | 2 | D | Other Liabilities |
| 7 | 3 (Revenue) | A | Sales Income |
| 11 | 3 | B | Other Income |
| 8 | 4 (Expense) | A | Cost of Goods Sold |
| 9 | 4 | B | Other Expenses |
| 18 | 4 | C | Payroll Expense |
| 10 | 5 (Equity) | A | Owners Equity |

IDs 12–16 are absent — the gap is evidence the groups were edited/maintained over
time (corpus corroborates: a `DELETE FROM [tblGLReportGroups]` statement sits in the
querydef dump next to the COA-reset deletes, `kb/05-query-sql.sql:4`, and the
maintenance form `frmGLzGeneralLedgerReportGroups` exists, `kb/04-mde-objects.tsv:177`).

### (b3) tblGLReportList — 13 rows, the legacy report-picker catalog

Columns: Report Category (TEXT 50), Report Name (TEXT 75), Query Name (TEXT 75),
Description (MEMO), Date Selectors (BOOL NOT NULL), Category Selectors (BOOL NOT
NULL), Image (OLE — **null in all 13 rows**), ReportNameDesc (TEXT 50).

Categories: **Accounts (3)**, **Financial (4)**, **Transaction (6)**. Report Name =
the legacy report names; Date Selectors true for Financial+Transaction, false for
Accounts; Category Selectors false everywhere. The descriptions are the decisive
parity evidence — verbatim:

- rptGLBalanceSheet: *"Prints a Balance Sheet for the selected timeframe, displaying
  each account sorted and grouped using the Sequence and Group specified in the
  Chart of Accounts."*
- rptGLIncomeStatement: *"Prints an Income Statement for the selected timeframe,
  displaying each account sorted and grouped using the Sequence and Group specified
  in the Chart of Accounts."*
- rptGLChartofAccountsReport: *"…also includes the account type, group, and sequence
  number, account and sub account descriptions, beginning balance, and current
  balance."*

Picker wiring (kb/05-query-sql.sql:177): the screen query is
`SELECT DISTINCTROW tblGLReportList.[Report Name], …ReportNameDesc, [Report Category]
FROM tblGLReportList WHERE [Report Category] = [Forms]![frmGLyReportSelectionScreen]!
[Report Type] ORDER BY [Report Name]` — i.e. tblGLReportList **is** a report catalog
feeding frmGLyReportSelectionScreen's category → report-name picker.

### (b4) tblGLChartofAccountTypes — 6 rows, lookup with one junk row

(0.0 → **null** — junk), 1 = Asset, 2 = Liability, 3 = Revenue, 4 = Expense,
5 = Equity. Matches the kb/03 inference and ERRS's hardcoded
`AutosAccountingImport.acctType()` (1..5) and `ck_ledger_account_type` exactly.

### (b5) tblGLChartofAccounts Group Type/Sequence — the grouping tags (context)

80 COA rows: **Group Type populated 80/80**; Group Sequence populated **79/80**
(single null: ID 68 = account 4710 PAYROLL BONUS EXPENSE, type 4 group C).
Sequences are shared within a group where the shop wanted same-rank accounts
(2C/3 FICA ×4; 4B/14 INSURANCE ×4; 4B/11 UTILITIES ×3; 4B/19 BANK CHARGES ×3).
Beginning Balance zero in 80/80 (matches kb/13). Per-type distribution:
Asset 15 (A/1..A/8 w/ gap, B/1..2, C/1..6), Liability 15, Revenue 13 (A/1..A/12,
B/1), Expense 32 (A/1, B/1..24 w/ dup ranks, C/1, C/3, C/null), Equity 5.

Example of why grouping ≠ code order (type 3, Revenue): legacy print order by
(Group, Sequence) is 3010, 3005, 3090, 3007, 3020, 3006, 3004, 3003, 3060, 3070,
3080, 3030, then B/3300 — while ERRS today prints code order 3003, 3004, 3005, …
The two orders materially differ on the shop's real data.

### ERRS current state (verified)

- `AutosImport`: only `tblGLChartofAccounts` + `tblGLTransactions` are consumed
  (dedicated set → `AutosAccountingImport`). The five cluster tables are in neither
  `TABLES` nor the dedicated set, so AutosImport's census footer already prints them
  as **"retained only in source"** — the honest disposition, already in place.
- `AutosAccountingImport.chart()`: 1:1 legacy COA → `ledger_accounts`
  (account_code = `Account[-Sub]`, account_type via hardcoded 1..5 map, verified
  80/80 present for shop 363 in the dev DB). Group Type / Group Sequence / Notes /
  Beginning Balance are dropped — kb/13 documents this ("Group Type/Sequence
  (report grouping) … no ERRS columns").
- `ledger_accounts` (portable-v1.sql:862): account_code, name, account_type,
  parent_account_id, active. **No report-grouping columns.**
- All eight `net.errs.internal.reports.gl.*` reports order flat:
  gl-balance-sheet + gl-income-statement `ORDER BY a.account_type, a.account_code`;
  gl-chart-of-accounts / gl-general-ledger / gl-txn-summary `ORDER BY a.account_code`;
  journal-style reports by entry_date. No grouping anywhere (grep of src/main/java
  for GLReport/ReportGroup: nothing).
- Report surface: `ReportFamily` beans (reportId/reportName/category/columns/
  legacyReportNames) + `ReportPageController` `/reports` index +
  `ReportApiController` `/api/v1/reports`. The 13 legacy report names are already
  covered by existing ReportFamily `legacyReportNames()` (kb/12-report-matrix.md).

---

## kb/08 FINDINGS (what legacy did)

**kb/08-implementation-spec.md §2.5b (Re-close / edit-after-close of a WO),
verbatim on the archive table:**

> "tblGLTransactionsArchive exists but is EMPTY in snap20 [V] — unused legacy
> table; do not model."

Context: §2.5b decodes the edit-after-close model (226 WOs carry >1 GL batch, all
2002–2004 old-convention; edit-after-close *appends* an additional batch instead of
reversing — a double-count defect ERRS must not reproduce; ERRS direction is
reversal + re-post). The archive table was the legacy app's intended home for
superseded journal content — and was never used for it (snap20 empty; the live MDB's
342 rows are auto-numbered empty stubs, CENSUS (a)).

**kb/03-db-schema.md §3 (Chart of accounts model), verbatim:**

> "Group Type A/B/C + Group Sequence order accounts within a type."

**kb/05 (queries/strings):** the report picker (`kb/05-query-sql.sql:177`, quoted in
CENSUS (b3)); `Select * FROM [tblGLPreferences]` (`:603`) — the only reader of prefs;
`DELETE FROM [tblGLReportGroups]` in the querydef dump (`:4`, reset/maintenance
family next to the COA-reset deletes). kb/05-mde-strings.md:25: "GL report picker:
tblGLReportList (Report Name, ReportNameDesc, Report Category) filtered by
frmGLyReportSelectionScreen."

**kb/07-vm-lab.md (GL UI reachability), verbatim:**

> "→ GL module is unreachable from the mapped UI in this build (open blocker);
> period close and UnPostGL cannot be run live until a path is found."

The GL forms exist in the MDE (frmGLyReportSelectionScreen,
frmGLzGeneralLedgerReportGroups, frmGLChartofAccounts, frmGLGeneralLedger, …) but
**no menu label or MenuRunCommand references them** in the final build; zero GL
screenshots among the 1,104 vm/shots captures. kb/12-report-matrix.md:401 echoes:
"GL reports (rptGL*): kb/07 sweep — GL module unreachable from mapped UI in this
build; ERRS still plans them under `gl` module because the engine posts journal
entries (kb/09), but legacy live parity is blocked."

**kb/13-history-import.md (import scope), verbatim:**

> "`tblGLChartofAccounts`: Beginning Balance (all zero in snap20), Group Type/Sequence
> (report grouping), Notes — no ERRS columns; Sub Account preserved in account_code,
> Sub Account Description in name."
>
> "`tblGLTransactionsArchive`: content-less stub rows (empty GL ID, zero amounts,
> Account ID 0) — not modeled (kb/08 §2.5b)."

and the out-of-scope list includes `tblGLPreferences/tblGLReport*/tblGLChartofAccountTypes`;
the privacy list includes "`tblGLPreferences.Fed Tax ID` (table not imported)" — moot
per CENSUS (b1) (all null).

**Net legacy behavior:** the shop's COA was fully tagged for report grouping
(80/80 Group Type, 79/80 Sequence, 13 named groups), and the legacy Balance Sheet /
Income Statement / COA-listing reports were *defined* to consume that grouping
(report-list descriptions, verbatim above). The picker catalog (tblGLReportList)
fed the GL report selection screen. In the final build the GL UI was unreachable
(kb/07), so grouping was configured and report-defined but not demonstrably clicked
through in this version — the usage question for ERRS is whether to reproduce the
*defined* behavior.

---

## DISPOSITION

### (a) tblGLTransactionsArchive stubs → **DROP (do not model). Recommendation, Jesse decides.**

Reasoning:

1. **Zero content.** The census shows 342 rows whose only populated field is an
   auto-numbered Transaction ID (1..342). GL ID null, amounts 0.0000, Account ID 0,
   all dates/Source/Operation null. There is nothing to audit, nothing to reconcile,
   no journal content — an empty row records no fact.
2. **kb already disposes it.** kb/08 §2.5b: "EMPTY in snap20 [V] — unused legacy
   table; do not model." The live census *confirms* the snap20 finding rather than
   contradicting it (the 342 live rows are content-less, matching kb/13's
   "content-less stub rows … not modeled").
3. **"Keep as audit rows" has no substance.** An audit row that records nothing is
   not an audit trail; keeping them in ERRS would mean importing 342 fabricated
   zero-amount ledger rows into `journal_lines`-shaped storage — directly against
   the engine invariant that journal content comes from real postings, and against
   the no-fabricated-rows principle. The 285 TxId "overlaps" with the live journal
   are auto-number collisions, not references to real entries.
4. **No ERRS action is even needed.** AutosImport already excludes the table; the
   census footer prints "tblGLTransactionsArchive: 342 retained only in source".
   The source MDB remains untouched — that *is* the audit trail for this decision.

Alternative considered and rejected: a retained-source marker row in ERRS (e.g. a
system note). Rejected — kb/13's retained-in-source documentation already covers it,
and this report is the decision record.

### (b1) tblGLPreferences → **DROP (do not import). Recommendation, Jesse decides.**

All 684 rows are identical and empty (CENSUS (b1)): there is no letterhead, no
slogan, no Fed Tax ID, no registration data anywhere in the table. There is nothing
to import, and the kb/13 privacy exclusion is moot. ERRS letterhead homes already
exist without this table: `shops` (name/address/city/phone — shop 363's row is
"Emergency Road & Repair Service", address fields NULL) and `check_writer_prefs`
(banking lane, FX-BANKING-CW.md — itself pending Jesse's letterhead pick; the only
real letterhead in the carryover is the tblCWPreferences "Emergency Road&Repair
Service" row). If Jesse ever wants legacy letterhead parity, the data to import is
in tblCWPreferences, not here.

### (b2–b4) Report-grouping cluster → **config is real; usage decision is Jesse's.**

The shop's COA is fully tagged (80/80 Group Type) and 13 named groups exist; the
legacy Balance Sheet and Income Statement were defined to group by Sequence+Group
(verbatim descriptions above). But the final build's GL UI was unreachable (kb/07),
so this is configured-and-defined behavior, not demonstrated-clicked behavior.
ERRS today prints the same statements in flat code order, which **materially differs**
on this shop's data (CENSUS (b5) example). Whether ERRS reproduces the legacy
group ordering is a product decision → PROPOSAL below, explicitly not implemented.

- tblGLReportList: **do not import** — it is a report *catalog*, superseded by
  ERRS's ReportFamily registry + `/reports` index (the 13 legacy names are already
  enumerated by existing `legacyReportNames()`; the picker's category→name navigation
  is what `/reports` + `category()` already do). Importing it would duplicate the
  ERRS report index with legacy data.
- tblGLChartofAccountTypes: **do not import** — superseded by the hardcoded
  `acctType()` map + `ck_ledger_account_type` CHECK (1..5 verified identical); the
  table's only extra row is junk (0.0 → null).

---

## PROPOSAL — GL report grouping (PROPOSAL ONLY — NOT IMPLEMENTED; migration NOT registered)

Gated on Jesse's decision: *should ERRS's GL financial reports reproduce the legacy
(Sequence, Group) ordering and group names?* If yes, the minimal faithful design:

### Schema draft — `db/gl-report-grouping-migration-0026.sql` (unregistered)

`ledger_accounts` is a portable-v1 baseline table: per the 0024/0025 pattern the new
columns must ALSO be baked into the `portable-v1.sql` baseline (integrator/shared-file
concern — not this lane), while errs_db_2 gains them through the ALTERs. One column
per ALTER (H2 2.x grammar, per the 0025 header note); parses on MySQL/MariaDB + H2.

```sql
-- 0026: GL report grouping (PROPOSAL — pending Jesse; see FX-GL-GROUPING.md).
-- Legacy evidence: tblGLChartofAccounts carries Group Type (TEXT 1) + Group
-- Sequence (Byte) on 80/80 and 79/80 rows (live census); tblGLReportGroups
-- (13 rows) names each (Account Type, Group Type) pair; rptGLBalanceSheet /
-- rptGLIncomeStatement are defined to print "each account sorted and grouped
-- using the Sequence and Group specified in the Chart of Accounts"
-- (tblGLReportList descriptions, verbatim in FX-GL-GROUPING.md).
-- ledger_accounts is a portable-v1 baseline table: columns also bake into the
-- portable-v1 baseline (0024/0025 pattern). One column per ALTER (H2 2.x).
ALTER TABLE ledger_accounts ADD COLUMN report_group_type VARCHAR(1) NULL;
ALTER TABLE ledger_accounts ADD COLUMN report_group_sequence INT NULL;

CREATE TABLE IF NOT EXISTS ledger_report_groups (
  shop_id BIGINT NOT NULL,
  account_type VARCHAR(20) NOT NULL,
  group_type VARCHAR(1) NOT NULL,
  group_name VARCHAR(50) NOT NULL,
  PRIMARY KEY (shop_id, account_type, group_type),
  CONSTRAINT fk_ledger_report_group_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT ck_ledger_report_group_type CHECK (account_type IN
    ('asset','liability','equity','revenue','expense'))
);
```

Notes: `report_group_sequence` is INT (legacy Byte 0–255; INT removes the ceiling
and matches ERRS's numeric style); NULL = untagged account (falls back to code
order). `ledger_report_groups` mirrors the legacy 13-row shape, shop-scoped. Seed
decision for Jesse: import the 13 group names **verbatim** (including the shop's
"Current Liabilties" typo — data fidelity) or corrected; recommendation: verbatim,
typo noted, owner can edit in UI later (same recoverable-pick reasoning as the
banking letterhead).

### MigrationRunner entry sketch (NOT registered — forbidden in this lane)

```java
new Migration("0026_gl_report_grouping",
        "/db/gl-report-grouping-migration-0026.sql",
        "SELECT report_group_type FROM ledger_accounts LIMIT 1"),
```

Effect-probe semantics per `MigrationRunner.run()`: if the column is already baked
into the H2 baseline, the version is recorded without re-running (0025 pattern);
errs_db_2 applies the ALTERs on first run.

### Import hunk sketch — `AutosAccountingImport.chart()` (gated on the migration)

Rides the existing 1:1 legacy-ID path (one ERRS account per legacy COA row; the
existing `account_code` seen-check already guards re-runs — no new seen-set needed,
the F10 dedup pattern does not apply to a 1:1 mapping):

```java
// in chart(), alongside the existing insert:
Object gt = r.get("Group Type");       // TEXT(1) A/B/C/D — trim, blank -> NULL
Object gs = r.get("Group Sequence");   // Byte, nullable (4710 is null) -> NULL
// INSERT INTO ledger_accounts (..., report_group_type, report_group_sequence)
// VALUES (..., ?, ?)  — gs null-safe (Number -> int; null -> SQL NULL)
```

Plus a one-time shop-scoped seed of `ledger_report_groups` from the legacy 13 rows
(same block, `INSERT IGNORE`/seen-set on (account_type, group_type) — this seed IS
dedup-shaped, F10 pattern if implemented).

### Consuming-surface sketch

- **gl-balance-sheet + gl-income-statement** (the two reports the legacy defined as
  grouped): add a `Group` column (LEFT JOIN `ledger_report_groups` on
  shop_id + account_type + report_group_type) and change
  `ORDER BY a.account_type, a.account_code` to
  `ORDER BY a.account_type, <group rank>, <sequence rank>, a.account_code`.
  **NULL-ordering caveat:** MariaDB sorts NULL *first* on ASC — untagged accounts
  must be pushed last explicitly (e.g. `COALESCE(report_group_sequence,
  2147483647)` or a CASE), and the ordering verified on BOTH MariaDB and H2.
  Untagged accounts (currently: any shop-created account) keep code order.
- **gl-chart-of-accounts** (optional parity): legacy rptGLChartofAccountsReport
  "includes the account type, group, and sequence number" — add Group/Sequence
  columns; ordering change optional (Jesse's call).
- **No picker surface.** The legacy frmGLyReportSelectionScreen + tblGLReportList
  catalog is superseded by ERRS's `/reports` index (ReportPageController) +
  ReportFamily `category()`; do not build a second catalog.
- Rejected alternatives: (1) `shop_preferences` KV — per-account relational tags
  (80 rows) do not belong in shop-level key-value; (2) `parent_account_id`
  pseudo-group accounts — groups are not accounts; it would pollute
  `journal_lines` FK semantics and every balance rollup; (3) importing
  tblGLReportList/tblGLChartofAccountTypes — superseded (see DISPOSITION).

---

## IMPLEMENTED

**Nothing — decision-gated.** No code, no migration, no test changed in this lane.

Why nothing was uncontroversially implementable:

- Both stub tables (archive 342, prefs 684) carry **zero content** — there is
  nothing to import even if the disposition were "keep"; the current
  retained-only-in-source behavior already *is* the keep disposition, honestly
  printed by AutosImport's census footer.
- The grouping schema + report re-ordering is product behavior (migration +
  report-surface change) — explicitly Jesse's call; the lane forbids registering a
  migration or changing product behavior unilaterally.
- tblGLReportList / tblGLChartofAccountTypes are superseded by existing ERRS
  structures (DISPOSITION) — importing them would add redundancy, not parity.

Verified-but-unchanged (the honest status quo): AutosImport excludes all five
cluster tables (census footer "retained only in source"); `AutosAccountingImport`
imports the COA 80/80 without grouping tags (kb/13-documented); the Python reference
importer (`~/git/autos2000/tools/import_history.py`) excludes the same five tables
(only tblGLChartofAccounts consumed) — ERRS and the reference agree.

---

## HANDOFF (out-of-domain findings — reported, NOT fixed)

1. **Legacy COA oddity, faithfully imported:** legacy COA ID 16 = account **1060
   "ACCOUNTS PAYABLE" typed as Asset** (Account Type = 1.0) — a legacy data
   quirk, not an import defect: ERRS imported it as `1060 ACCOUNTS PAYABLE asset`
   (verified in dev DB, shop 363), and `ck_ledger_account_type` allows it. The
   engine posts AP to 2000 (liability), so 1060 is presumably dead, but COA-listing
   reports will show an AP-named asset. Owner: AutosAccountingImport/COA lane.
2. **Shop-363 ledger_accounts count = 83, not 80:** 80 legacy (1:1 verified against
   the live COA dump) + `1200 INVENTORY` (engine `AccountMap.INVENTORY_ASSET`,
   `EngineHolder`) + 2 `CLZ…` close-fixture accounts (close-process test artifacts
   in the shared dev DB). No import fidelity issue; noted so future censuses don't
   re-chase the delta.
3. **GlPreferencesReport semantics:** the ERRS `rptGLPreferences` parity report
   (`net.errs.internal.reports.system.GlPreferencesReport`) emits engine config
   (Shop ID / Tax Policy / Negative Policy), not legacy letterhead semantics. Moot
   for this shop (no letterhead data exists in tblGLPreferences — CENSUS (b1));
   the only carryover letterhead is the tblCWPreferences row pending Jesse's pick
   (FX-BANKING-CW.md). Owner: reports lane, if letterhead parity is ever wanted.
4. **kb/13 privacy note is stale:** "tblGLPreferences.Fed Tax ID (table not
   imported)" — the column is null in all 684 live rows; nothing was ever exposed.
   kb revision candidate, not ERRS code.
5. **Grouping-config maintenance evidence:** corpus `DELETE FROM [tblGLReportGroups]`
   (kb/05-query-sql.sql:4, reset/maintenance querydef family) + the ID 12–16 gap +
   form frmGLzGeneralLedgerReportGroups — grouping was shop-maintained, so if
   Jesse approves the proposal, group names should be owner-editable, not
   import-frozen.
6. **Dev-DB hygiene observation (no action):** `errs_db_2` carries ~37k TEST SHOP
   rows; shop 363's `shops` letterhead fields are NULL (consistent with the carryover
   having no GL letterhead data).

---

## TESTS

No code changes → no test runs, no RED/GREEN cycle (lane rule applies to code
changes; this lane produced evidence only). Evidence base, all read-only:

- **Live-MDB census probes** (Jackcess 4.0.7, `DatabaseBuilder … setReadOnly(true)`,
  jshell scripts + logs under `~/.hermes/cache/scratch/opencode/`):
  - `fx-gl-census.jsh` → `fx-gl-census.log`: table row counts; archive stub shape
    (342/342 null GL ID, 0.0000 amounts, Account ID 0, null dates/Source/Operation;
    TxId 1..342; 285/342 main-table TxId collisions, 0 GL-ID overlap); prefs column
    stats (run aborted mid-section by a jshell `\u0001` char-literal error — see
    next); ReportGroups/ReportList/AccountTypes full dumps; COA Group
    Type/Sequence distribution; Beginning Balance all-zero.
  - `fx-gl-census2.jsh` → `fx-gl-census2.log`: prefs grain (distinct
    full-row-signatures = 1; all text columns null ×684; Maximize on 640 = false);
    full untruncated tblGLReportList descriptions (the grouping-parity quotes);
    the null-Group-Sequence account (ID 68 = 4710 PAYROLL BONUS EXPENSE).
  - `fx-gl-census3.jsh`: full 80-row COA dump with (ID, Type, Account, Sub, Group
    Type, Group Sequence, descriptions) — the grouping-tag evidence and the
    1060-asset finding; byType = {1:15, 2:15, 3:13, 4:32, 5:5}.
- **Dev DB** (`docker exec errs-engine-db mariadb … errs_db_2`), read-only:
  ledger_accounts counts by type (shop 363: 83 = 80 legacy + 1200 + 2 CLZ fixtures;
  1:1 legacy verification), shops row for 363.
- **Corpus/kb reads** (~/git/autos2000): kb/03-db-schema(-raw).sql, kb/05-query-sql.sql,
  kb/05-mde-strings.md, kb/04-mde-objects.tsv, kb/07-vm-lab.md, kb/08-implementation-spec.md
  §2.5b, kb/12-report-matrix.md, kb/13-history-import.md; vm/shots (1,104 captures,
  zero GL screenshots); tools/import_history.py (exclusion parity).
- No running ERRS instance was needed (no runtime change); no port touched.