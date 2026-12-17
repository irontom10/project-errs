# PARITY-ACCOUNTING — Autos2000 accounting/inventory parity lane

Branch `worker/parity-accounting-inventory` (6 local commits on `b8303c1`,
never pushed). Scope per CONVENTIONS.md: money mutations only through
engine services; no migrations in this lane; every new UI workflow
browser-verified (Playwright/Chromium headless against the private dev
instance on 127.0.0.1:8093, dev profile, loopback only).

Legacy evidence base: `~/git/autos2000/kb` (schema
`kb/03-db-schema-raw.sql`, rules `kb/06`, VM decode `kb/07-vm-lab.md`,
spec `kb/08`, import scope `kb/13-history-import.md`, matrix
`kb/15-parity-matrix.md`) and the MDE string corpus
`kb/corpus/Autos2000-mde-str16.txt`.

## Commits (each a verified increment; locked suite green at every step)

| Commit | Surface | Suite | Browser |
|---|---|---|---|
| `2396c57` | AR over-allocation Validation 400 + reference width cap 112 | 502/502 | (engine-level, prior lanes' flows) |
| `b8d47b0` | Inventory backorder + worth lists | 507/507 | 19/19 + 5-list re-verify 11/11 |
| `9b60752` | Chart of accounts maintenance (legacy edit dialog) | 511/511 | 12/12 |
| `04d9c95` | Work Order GL Account Setup (frmMCIAcct / tblMCIAcct) | 514/514 | 8/8 |
| `ed5b13b` | GL Adjustments (frmGLzGLAdjustments) | 519/519 | 11/11 |
| `1635c72` | Period Close (frmGLyGeneralLedgerCloseDialog) | 523/523 | 10/10 |

Suite logs committed alongside each increment: `logs-fullsuite-c1.log` …
`logs-fullsuite-c6.log` (each `EXIT=0`, `BUILD SUCCESS`, run under
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test`).

## Per-form disposition

### IMPLEMENTED

**frmGLWOAcctSetup — Work Order GL Account Setup** (`04d9c95`)
- `/accounting/setup` GET+POST + nav "GL Account Setup"
  (`AccountingPageController`), template
  `internal/pages/accounting/setup.html`.
- Legacy `tblMCIAcct` (18 cols, schema line 634) vs ERRS 13-slot engine
  set: only engine-consumed slots exposed — woTotal, partsRevenue,
  laborRevenue, subletRevenue, shopSupplies, salesTax, discounts, ar, ap,
  partsCog, checking, inventoryAsset, apExpense. Legacy labels from
  corpus 16593–16760.
- Per-shop overrides persist as `shop_preferences` keys
  `accountSlot.<slot>` (migration 012 table, no new migration);
  `EngineHolder.config()` layers prefs over env defaults;
  `EngineHolder.invalidate()` drops the cached engine after save so the
  next use rebuilds (legacy tblMCIAcct was one company-wide row; ERRS is
  multi-shop, so each shop persists its own codes).
- `saveSetup` validates the FULL slot set (each code exists + active in
  the served shop — the engine fails closed otherwise), upserts all,
  invalidates.
- Tests: `GlSetupTest` (3) — labels + 13 selects, override round-trip
  proving the engine rebuild resolves the new code, blank/unknown/
  inactive rejected with nothing written.
- Browser: 8/8 — nav entry, legacy labels, 13 slots, override →
  engine rebuild → restore via the real form.

**Update Chart of Accounts dialog (chart maintenance)** (`9b60752`)
- `/accounting/chart/new`, `/accounting/chart/{id}/edit`,
  POST `/accounting/chart` + API `/api/v1/accounting/chart`; chart page
  Add Account + row edit links.
- `saveAccount` validation: code ≤40 / name ≤200 required; type from the
  legacy five (+ asset first-class, `ck_ledger_account_type`); parent
  cycle guard (self/cycle/foreign-shop → 400, depth > 20 → Invariant);
  duplicate code per shop → Duplicate 409; foreign-shop edit → 404.
- Checkbox semantics: trailing hidden `active=off` after checkbox
  `value=on`; absent param = active (legacy default).
- Legacy Beginning Balance / Group Sequence / Group Type have no ERRS
  columns — disabled inputs with an honest note (see BLOCKED below).
- Tests: `GlChartEditTest` (4). Browser: 12/12.

**frmGLzGLAdjustments — GL Adjustments** (`ed5b13b`)
- `/accounting/adjustments` GET+POST + nav "GL Adjustments"; template
  `gl-adjust.html` mirrors the legacy datasheet (corpus 17030+): Date +
  Reason, G/L account lines each a single Debit OR Credit Amount
  (legacy Detail0 columns), live Total Debits / Total Credits footer,
  Add-line/Remove rows.
- Balanced manual entries posted ONLY through the engine
  `JournalPoster` as `gl_adjustment` entries — immutable, numbered,
  idempotency-keyed, reversible (`JournalPoster.reverse`). Validation
  mirrors the legacy form: reason required, ≥2 lines, positive
  single-side amounts, active accounts of the served shop, Total Debits
  == Total Credits (400 Validation, not the poster's 500 Invariant).
- Entry detail toolbar now shows Source (source_kind) + Reference.
- Tests: `GlAdjustmentTest` (5) — balanced post flows to the GL list,
  validation rejections, foreign-shop account, API + page-form surfaces.
- Browser: 11/11 — nav, legacy labels, 3 initial lines, fixtures, live
  totals + balanced indicator, Add line, submit → entry detail, GL grid.

**frmGLyGeneralLedgerCloseDialog — Period Close** (`1635c72`)
- `/accounting/close` GET+POST + nav "Period Close"; template
  `close-period.html` mirrors the legacy dialog (corpus 17040+): From/To
  dates + required Equity Account ("RE Acct Sub ID", equity-type only) +
  legacy confirmation text ("Are You Sure You Want to Close all
  Accounts? …").
- kb/07-vm-lab decode: legacy zeroes Revenue (Account Type 3) / Expense
  (Type 4) into the equity account ("Closing Zero Revenue and Expense
  Accounts"). ERRS balances are derived from immutable journal lines, so
  one balanced `gl_close` entry IS the roll-forward: each
  revenue/expense account's cumulative sum restarts after the close, and
  the entries remain queryable (the legacy archive is inherent).
- Validation mirrors the dialog: equity account required, must exist +
  be active + be equity ("You did not select a Retained Earnings
  Account"); empty period is a 400, never a silent empty entry.
- Idempotent per period: source_reference `CLOSE-<from>-<to>` — a second
  close with new activity raises Duplicate 409, no double-posting.
- Tests: `GlCloseTest` (4) — exact line + derived-balance assertions
  (assets untouched), duplicate 409, validation rejections, API +
  page-form surfaces; isolated 2001 fixture period (ambient
  revenue/expense activity is 2026+ only).
- Browser: 10/10 — nav, legacy labels, fixtures, seed activity, equity
  select, close via the real form, entry detail, GL grid, re-close 400.

**frmInventoryPartsBackorder + frmInventoryWorth** (`b8d47b0`)
- Part-level views; on-hand = movement ledger sum; unit cost = latest
  shop movement cost with `vendor_parts` fallback; retail = price level
  A; worth filters `on_hand <> 0`; backorder predicate `stock_item AND
  reorder_quantity >= 1`.
- Tests: `InventoryBackorderWorthGridTest` (5). Browser: 19/19; the 5
  re-verified inventory lists (history/on-hand/order/adjust/backorder)
  re-verified against imported shop-363 data: 11/11.

**AR over-allocation** (`2396c57`)
- `ArService.allocateOne` over-allocation now `ErrsException.Validation`
  (400, was 500); `postPayment` reference capped at 112 chars (8-char
  "PAYMENT-" key + 112 = VARCHAR(120)).
- Tests: 4 added across `EngineArApTest`, `ArBoundaryValidationTest`,
  `EnginePaymentIsolationTest`, `EngineAccountingTest` (the old
  overpaymentRejected-500 pin was the defect).

### BLOCKED (exact evidence)

**Saved report definitions — frmGLReportList / frmGLzReportsListSubform /
frmGLyReportSelectionScreen (saved defs), tblGLReportList /
tblGLReportGroups / tblGLPreferences**
- Legacy tables absent from ERRS schema: `kb/03-db-schema-raw.sql`
  lines 426–458 (tblGLPreferences, tblGLReportGroups, tblGLReportList
  with Report Category/Name/Query Name/Description/Date Selectors/
  Category Selectors/ReportNameDesc).
- Deliberately not imported: `kb/13-history-import.md:116` lists
  `tblGLPreferences/tblGLReport*` in the not-in-import-scope set.
- ERRS reports are code-registered `ReportFamily` implementations
  (`internal/reports/ReportFamily.java`; the 8 GL families live in
  `internal/reports/gl/`, this lane) — but the catalog/registry
  infrastructure (`ReportService`, `ReportPageController`) is outside
  this lane's ownership, and a lane-owned persisted equivalent would
  need a migration (forbidden) or shop_preferences JSON the registry
  does not read.
- Partial parity already stands: the /reports GL category lists the 8
  standard GL families (`kb/15-parity-matrix.md:181`,
  frmGLyReportSelectionScreen verified via registry sweep, line 191).
- Smallest future equivalent: `shop_preferences` key holding JSON
  report definitions, consumed by ReportService (reports lane), or a
  migration adding a tblGLReportList-shaped table.

**Payment types — frmPaymentTypes / frmPaymentTypeSub, tblTypeofPayment**
- Legacy table (schema line 1054: PaymentTermsID, TypeofPayment,
  DiscountPercent, DiscountDays, Days, UseWithAR) deliberately not
  imported; names preserved on invoices: `kb/13-history-import.md:116`
  and `:173` ("payment_terms = tblTypeofPayment name of the WO's first
  payment terms").
- ERRS source of truth for terms: `invoices.payment_terms VARCHAR(100)`
  (portable-v1.sql:652); the WO detail terms select renders from
  `SELECT DISTINCT payment_terms FROM invoices`
  (`WorkOrderViewService.terms()`, workorder lane — forbidden to modify
  here). `kb/15-parity-matrix.md:317-318` already records frmPaymentTypes
  verified / frmPaymentTypeSub partial on exactly this basis.
- No ERRS consumer exists for DiscountPercent / DiscountDays / Days /
  UseWithAR (grep: only a WorkOrderService comment referencing the
  UseWithAR gate semantics already handled by the AP/AR marker pair).
- A maintenance UI would need a new table (migration forbidden) or a
  shop_preferences list the WO lane does not read → dead end without a
  cross-lane change.

**frmAPOption — AP options dialog**
- `kb/15-parity-matrix.md:39`: "legacy AP options dialog has no backing
  table (MDE compiled — behavior unresolvable beyond form name); owner
  /ap list/search/detail/payments/sublets verified; shop settings live
  in /system/settings (design delta)". Also `kb/11-coverage-matrix.md:346`.
- No ERRS surface needed beyond what /ap + /system/settings already
  cover; nothing further resolvable from shipped artifacts.

**frmGLUtilities — guarded utilities** (corpus 16520–16560;
`kb/07-vm-lab.md:1008`)
- Legacy buttons: Archive General Ledger Transaction Records / Clear
  General Ledger Transaction Records / Zero All General Ledger Beginning
  Balances / Erase All Accounts in the Chart of Accounts / Change Data
  Tables to Another Company; From/To date + Confirmation Code guard.
- ERRS dispositions, per button:
  - Archive / Clear GL Transaction Records — journal entries are
    immutable and never deleted; the entries ARE the archive (a Clear
    would violate the immutability invariant every other surface
    relies on). No-op by design, not by omission.
  - Zero All Beginning Balances — requires a Beginning Balance column on
    the chart (`tblGLChartofAccounts.[Beginning Balance]`); ERRS
    `ledger_accounts` has no such column (portable-v1.sql:806–819);
    adding it is a migration — forbidden in this lane. Period Close is
    the implementable equivalent (closing journal entry).
  - Erase All Accounts in the Chart of Accounts — destructive bulk
    delete against the shop-isolation + immutability invariants; no
    ERRS consumer for a half-erased chart.
  - Change Data Tables to Another Company — not applicable: ERRS is
    multi-tenant by design (`shops` table; per-shop scoping everywhere).
- `UnPostGL` (delete tblGLTransactions by GL ID / yymmdd prefix,
  `kb/06-business-rules.md:15`): trigger/menu not located in strings —
  open question, no ERRS surface (entries are immutable; reversal via
  `JournalPoster.reverse` covers the "unpost" intent).

**Beginning Balance / Group Sequence / Group Type on the chart**
- `tblGLChartofAccounts` carries Beginning Balance / Group Sequence /
  Group Type; ERRS `ledger_accounts` has none of the three (schema
  above; `ck_ledger_account_type` covers only the type column). Chart
  edit renders them as disabled inputs with an honest note
  (`9b60752`); Period Close covers the beginning-balance roll-forward
  semantics via the closing entry.

### HANDOFF (cross-lane, with the exact change point)

- **Payment types maintenance** → workorder lane: switch
  `WorkOrderViewService.terms()` from `DISTINCT invoices.payment_terms`
  to a maintained list (e.g. `shop_preferences` key `paymentTerms`),
  with an accounting-lane maintenance page; until then the derived list
  is the source of truth.
- **Saved report definitions** → reports-lane owner: wire
  `ReportService`/`ReportPageController` to a persisted definition list
  (shop_preferences JSON or a tblGLReportList-shaped migration), or
  accept the code-registered catalog as the parity decision.
- **Live VM experiments** (coordinator-owned, recorded not executed):
  close-dialog VBA beyond the corpus-decoded text (exact roll-forward
  arithmetic), frmAPOption behavior, Between-dates semantics on
  backorder/worth, UnPostGL trigger.

## Invariants held

1. Money mutations ONLY through engine services — `JournalPoster`
   (adjustments/close), `ArService` (payments/allocations); no
   template-side totals, no raw GL writes anywhere in this lane.
2. Journal entries immutable + reversible + idempotent: posting via
   `JournalPoster.post` (entry numbers per shop+day, advisory-lock
   serialization), reversal via `reverse` (posted-only,
   already-reversed guard), idempotency on
   `(shop_id, source_kind, source_reference)` → Duplicate 409.
3. Balance enforced twice: service-level pre-check (400 Validation) and
   the engine's own check (Invariant 500 as backstop).
4. Shop isolation: every account/pref/entry query scoped by `shop_id`;
   foreign-shop accounts rejected (404 edit / Validation adjust+close).
5. Engine fails closed: every account slot must resolve to an active
   account in the served shop before a config save is accepted.
6. Fixture hygiene on the shared disposable DB: `System.nanoTime()`
   suffixed codes, deletes in `finally` blocks.

## Test totals

- Pre-lane baseline: 498 tests (502 at commit 1 minus 4 added there).
- This lane added 25 tests: 4 (AR) + 5 (inventory backorder/worth) +
  4 (chart edit) + 3 (GL setup) + 5 (GL adjustments) + 4 (period close).
- Final locked suite: **523/523 green, BUILD SUCCESS, EXIT=0**
  (`logs-fullsuite-c6.log`); green at every intermediate increment
  (502 → 507 → 511 → 514 → 519 → 523, logs c1–c6 committed).

## PRE-EXISTING FAILURES

None. The full locked suite was green at every increment of this lane;
no failure observed at baseline or afterwards required a workaround.

## Cleanup proof (shared dev DB `errs_db_2`, shop 363)

Verified by SQL after each browser run (queries quoted from the runs):
- `ledger_accounts` codes `SUW%` / `ADJ%` / `ADJB%` / `CLZ%` /
  `CLZB%`: **0 rows**.
- `shop_preferences` keys `accountSlot.%`: **0 rows** (setup save writes
  the full 13-slot set; deleted after the browser run — shop back to
  its pre-lane 20 prefs).
- Fixture journal entries (ADJ-/CLOSE- references, pre-2020 dates):
  **0 rows**; browser entries 2959/2960/3606/3607 deleted with their
  lines (2+2+6 rows) and accounts (153861–153864, 160887–160890).
- Dev instance on 8093 stopped by PID (listener pid 403310 killed;
  port 8093 free, curl no response) before this report.
- Untracked-only residue: `logs-dev-8093.log` (dev instance log),
  intentionally not committed.

## Open evidence questions (recorded, not implemented)

1. Between-dates filters on backorder/worth: legacy
   frmInventoryPartsBackorder/frmInventoryWorth carry Between-date
   controls; the ERRS lists derive on-hand from the whole movement
   ledger without a date filter. Needs a live experiment to confirm
   whether the legacy filter scopes the on-hand derivation or only the
   display order.
2. Worth price sources on ambient data: shop 363 has zero `part_prices`
   rows for levels A–D and empty `vendor_parts`, so worth values are
   largely zero; derivation (cost = latest movement cost, vendor_parts
   fallback; retail = price level A) documented honestly in `b8d47b0`.
3. Unexposed tblMCIAcct slots: Labor/Sublet COG, FET, Core, Haz and
   AP/AR Credit are not exposed on /accounting/setup because no ERRS
   engine slot reads them (commit `04d9c95`); exposing them would be
   config-only noise until the engine consumes them.
4. UnPostGL trigger/menu not located in the string corpus
   (`kb/06-business-rules.md:15`) — no ERRS surface; reversal covers
   the intent.
