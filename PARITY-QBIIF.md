# PARITY-QBIIF.md — kb/15 frmImportFromQB close: QuickBooks .iif import

Lane: implementation (kb/15 row 34, previously OPEN). Branch
`worker/parity-qbiif`, worktree `/tmp/opencode/wt-parity-qbiif`, base
`a348a38`. Date: 2026-12-17. Local commits only — nothing pushed.

Supersedes the OPEN disposition at `PARITY-KB15.md` line 84 (row 34
`frmImportFromQB`): the named blocker ("no IIF reader exists … IIF-import
implementation is outside this disposition lane's small-fix allowance")
is resolved by the three commits below. The legacy form remains
name-only in the corpus; the derived field map is the INVERSE of the
shipped export surface (citations below), not a guess at legacy
controls — see HANDOFF for the legacy-VM questions this leaves open.

## Commits

| Commit | Content |
|---|---|
| `c30ec63` | `QbIif.read` — header-map IIF parser (`!TRNS`/`!SPL`/`!ENDTRNS`) with per-transaction zero-sum validation; 20 contract tests |
| `2cedfda` | `QbImportService` — inverse field map → engine journal, fail-closed account resolution, docnum/hash dedup, audit row; 7 tests |
| `053a8f6` | Owner-gated `POST /system/data-utilities/qb-import` + QB Import tab + utilities-tab link; 5 H2 controller tests |

## IMPLEMENTED

### 1. Parser — `QbIif.read` (`src/main/java/net/errs/internal/system/QbIif.java`)

Reads the exact format `QbIif.write` emits (header map at
`QbIif.java:21-29`, writer docs at `:34-42`). Contract (pinned by
`QbIifTest`, 20 tests):

- Decoding uses the file's OWN `!TRNS`/`!SPL` header field map — column
  order/extra fields tolerated, reordered headers decode correctly.
- All failures are `ErrsException.Validation` carrying "line N" +
  reason: malformed headers, short data rows (column count must equal
  header map size + 1), unparseable dates (`MM/dd/yy`), per-transaction
  sums that do not balance to zero, all-zero transactions.
- Returns `List<QbIif.Tx>` (TRNS + ordered SPL rows).

### 2. Import service — `QbImportService` (`src/main/java/net/errs/internal/system/QbImportService.java`)

Mirror of the export surface. Flow: parse first (a malformed file
fails before the DB is touched) → resolve every account label (all
offenders listed, fail closed) → ONE `EngineDb.inTx` posting every
entry + one audit row.

**Derived field map (inverse of the export).** The export writes each
WO as one `GENERAL JOURNAL` transaction from its latest non-reversed
`workorder_close` journal entry (`InterchangeExportService.buildTx`,
`:386`, journal lookup `:390-399`). The import inverts it:

| Export (source) | Import (this lane) |
|---|---|
| ACCNT label = `labels.getOrDefault(slot, slot)`, labels from shop prefs `qbPrefKey(slot)` (`InterchangeExportService.java:447-458`, `qbLabels` `:499`) | Invert `qbLabels` slot→label to label→slot (same pref read, same fallback to slot name); slot → canonical code via `EngineHolder.slotDefaults()` + per-shop `accountSlot.*` overrides → `AccountMap.load`; fallback: exact case-insensitive `ledger_accounts.name` (active only) |
| TRNS `AMOUNT` = +WO total (`QbIif.java:34-35`) | TRNS positive → journal debit (`QbImportService.java:37`) |
| SPL credit sides: parts/labor/sublet/shop, negative amounts (`QbIif.java:36-40`) | SPL negative → journal credit; positive SPL = the writer's discount balancing row → debit (`QbImportService.java:40-42`, `:257`); zero-amount SPL rows dropped (writer emits unused groups at 0.00; `JournalPoster.validateLines` rejects zero lines) |
| DOCNUM = WO# (`QbIif.java:35`) | Duplicate key (below) |
| MEMO = `WO # <WO>  <Customer>  <Lic#>` (`QbIif.java:35`) | Entry `description` = TRNS MEMO, else "QB IIF import transaction N" |
| Tax SPL NAME "State Board of Equalization", 0.00 when exempt (`QbIif.java:38-40`) | Mapped by ACCNT (tax slot) like any other SPL; NAME is not load-bearing |
| Money `money()` = `Money.round2` plain (`InterchangeExportService.java:582`) | `BigDecimal` parsed per row; per-transaction zero-sum enforced by the parser before any write |

Fail-closed guards: unresolvable labels list ALL offenders before any
posting; an incomplete shop account map (`AccountMap.load` throws
`Mapping`) is wrapped as `Validation` (400, import contract) instead of
the 500 Mapping default.

**Duplicate protection — decision: Java-level idempotency, NO migration.**
`JournalPoster` already enforces idempotency on
`(shop_id, source_kind, source_reference)`. The service posts with
`source_kind='qb_iif_import'` and:

- mode `docnum` when EVERY TRNS carries a unique, non-blank DOCNUM
  ≤ 80 chars (fits `source_reference VARCHAR(120)`): reference = DOCNUM;
- mode `hash` otherwise: reference = first-8-bytes SHA-256(file) hex +
  "-" + 1-based transaction sequence.

Any `Duplicate` aborts the WHOLE import (one transaction — nothing is
written). Documented choice: docnum is the stable business key the
export itself emits; hash covers files without one.

**Audit row** (`errs_audit_events`, pattern
`EngineAudit.bind` + `detail`): one row per successful run —
`action='QB_IIF_IMPORT'`, `before_value='file=<name>'`,
`after_value='transactions=N; entries=[ids]; hash=…; dedup=mode;
user=<id>'`; actor = the importing user. Constants
`SOURCE_KIND`/`AUDIT_ACTION` at `QbImportService.java:71,74`.

### 3. Controller surface — `DataUtilityController` (`src/main/java/net/errs/portable/DataUtilityController.java`)

`POST /system/data-utilities/qb-import`:

- Owner gate identical to every other data-utility mutation
  (`requireOwner`, `allowedModules == null`) — clerk/anon → 403.
- Upload validation mirrors the `.mdb` shape for `.iif`: nonempty file,
  `.iif` suffix; bytes stay in memory (no disk staging).
- Audit actor bound per request; success redirects to
  `data-utilities?tab=qb-import&qbimport=1&transactions=N&dedup=mode`
  (status line in the template); error contract: Validation → 400,
  Duplicate → 409.
- New "QB Import" tab registered in
  `SystemPageController.dataUtilities` (`tabs.put("qb-import", …)`) +
  owner-gated upload form in `data-utilities.html` + an
  "Import From QuickBooks" link beside "Export To QuickBooks" on the
  utilities tab (mirror discoverability).

**Migration decision: NONE.** No DDL — the journal tables,
`errs_audit_events` and `journal_entries.source_kind/source_reference`
already exist (migration 0020 family); dedup rides the existing
`JournalPoster` idempotency path. All SQL is bind-parameter-only
(H2 MODE=MySQL compatible); no shared SQL fragments were added, so
`H2GridSqlCompatTest` needed no extension.

## Verification

### Test totals

- New this lane: `QbIifTest` 20 + `QbImportServiceTest` 7 +
  `DataUtilityQbImportTest` 5 = **32 tests**.
- Full serialized suite (`flock /tmp/errs-tests.lock ./mvnw test`,
  surefire XML counted): **758 tests, 0 failures, 0 errors, 0 skipped**.
- Neighbour regressions re-run green: `DataUtilityControllerTest` 13,
  `DataUtilitiesRestorePageTest` 3.
- `QbImportServiceTest` covers: writer-output happy path (balanced
  shop-scoped entries, per-account-code assertions, audit contents,
  other-shop isolation), duplicate re-import (no partial writes),
  hash-mode dedup incl. ledger-name fallback labels, tampered
  imbalanced rejection (line + residual amount), unresolvable-labels
  fail-closed (both offenders listed), incomplete-account-map
  Validation, header-only rejection. Children-first `@AfterEach`
  cleanup; before/after DB snapshots identical (zero residue).

### Browser verification (port 8103, dev profile, loopback only)

Private instance on 127.0.0.1:8103 (8090/8091 untouched — other
lanes' instances). Fixtures (owner `QBIIF-OWNER` + 8 `qb*` prefs the
export's `requireQbAccounts` guard needs) seeded per the KB15 wrapper
pattern and removed afterwards. Playwright probe
`errs-browser-qbiif.mjs`: **24/24 PASS**, zero JS console errors.

Flow: owner sign-in → QB Import tab renders (`.iif` input, submit,
mirror link) → export day 2026-12-17 (226 WOs with close journals) to
`QBExport-20261217-032854.iif` → download the exact file → import via
the new form → redirect `transactions=226&dedup=docnum` + status line →
GL page renders → tampered file (one TRNS amount +1.00) → **400** with
"line N … unbalanced" error page → duplicate re-import of the original
→ **409** naming `qb_iif_import`.

DB-side proof (`DbCheck.java`, `qbiif-dbcheck.json`):

```
entries=226 (== exported), unbalancedEntries=0, lines=452,
linesForeignAccount=0, otherShopImportEntries=0, auditRows=1,
auditNamesFile=true, auditCountsTx=true, auditActorIsFixture=true,
wrongEntryDate=0
```

Every imported entry balances; every line posts to a shop-363 account;
no other shop carries `qb_iif_import` entries; the audit row names the
uploaded file, the transaction count and the importing user.

Evidence: `~/.hermes/cache/scratch/opencode/qbiif/` —
`qbiif-probe-results.json`, `qbiif-dbcheck.json`, shots
`qbiif-authenticated|data-utilities-qb-import|data-utilities-utilities|
qb-export-created|import-status|gl-page|tamper-rejected|
duplicate-refused.png`, plus `qbiif-fixtures.sh`,
`qbiif-cleanup.sh`, `DbCheck.java`, run logs.

### Cleanup proof (zero residue)

`qbiif-cleanup.sh` output — before: 226 entries / 452 lines / 1 audit
row / 226 QB marks / 8 prefs / 1 fixture user / 1 export file; after:
**all 0**. Lane markers on `errs_db_2` re-checked post-cleanup:
`qb_import_entries=0`, `qb_import_audit=0`, `orphan_lines=0`.
`exports/` empty; worktree clean; 8103 instance stopped (8090/8091
untouched).

## BLOCKED

None.

## HANDOFF

- Owned by this lane: `QbIif.java` (read/write), `QbImportService.java`
  + test, `DataUtilityController.java` qb-import endpoint +
  `DataUtilityQbImportTest`, `data-utilities.html` tab/link,
  `SystemPageController` tab registration. `InterchangeExportService.java`
  was READ-ONLY reference (untouched).
- The import is the exact mirror of the export: a file produced by
  `QbIif.write` round-trips (proven live, 226 transactions). Hand-built
  IIF files decode via their own header map (parser test coverage).
- Import posts with `source_kind='qb_iif_import'`; the export surface
  only reads `workorder_close` entries, so imported history is never
  re-exported (same isolation the existing imported-history path has).

### Legacy VM questions (list — do not block)

`frmImportFromQB` is name-only in the corpus (373/35407/58755/74655/
78912/80664 — form-name listings; the MDE is compiled with no control
definitions). The field map here is derived from the shipped export
surface, not from legacy controls. A coordinator-owned live-VM pass
could answer:

1. Did the legacy form accept `.iif` directly, or convert from another
   format (e.g. QB-translated text) before importing?
2. Did the legacy import validate per-transaction balance, or reject
   whole files on any imbalance (the ERRS import rejects the whole file
   — parser zero-sum + all-or-nothing posting)?
3. Did the legacy form offer options (include-previously-exported,
   duplicate handling, date-range filters) that ERRS should mirror?
4. Legacy date semantics: did imported transactions keep the IIF DATE
   as entry date (ERRS does) or post at import date?

None of these block the surface: the ERRS behaviour is documented,
fail-closed and audited; the questions only refine future parity
fidelity.
