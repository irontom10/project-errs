# FX-WO-STATUS.md — fx-wo-status-parity

Queue item: "the statuses in autos 2000 are different than the ones we
have here" (Jesse). Evidence: `~/git/autos2000/vm/shots/
open-wo-status-vocabulary.png` (legacy Open Work Orders grid, Status
column), `~/git/autos2000/vm/shots/addwo8.png` (new-WO flow, Status
combo), legacy MDB + corpus probes below.

## Legacy research (basis for every decision below)

- **Legacy stores human wording and renders it verbatim.** The WO edit/
  detail form's status control is a combo with a fixed value list
  (corpus `Autos2000-mde-str16.txt` 32572-32574):
  `"Estimate";"In Work";"On Hold";"Completed";"Invoice";"Parts Ordered";
  "Wtg on Cust CB";"Special Order"`. Every grid/query passes `Status`
  straight through (qryOpenTickets selects `tblWorkorders.Status`; form
  record sources at corpus 6030/38209/79306). There is **no display
  mapping layer in legacy** — the stored text *is* the rendered text.
  The screenshot's `in_progress`/`waiting` cells are the VM research
  copy seeded with ERRS-shaped tokens; the authoritative MDB holds the
  human wording.
- **Legacy MDB census** (`autosdata_20260129_044001.mdb`, 14,410 WOs,
  mdb-json): `Completed` 14396 (3 of them with `Inprogress=1`),
  `Estimate` 10, `In Work` 6, `On Hold` 1. Staging `AutosData.mdb`:
  `In Work` 1, `Completed` 20, `Estimate` 2, NULL 3. No `open`, no
  `Invoice`/`Parts Ordered`/`Wtg on Cust CB`/`Special Order` rows.
- **Open/closed is the `Inprogress` flag, not the Status value**
  (`kb/08-implementation-spec.md`: close = Status→Completed +
  Inprogress→0; reopen = Inprogress 0→1 with Status *unchanged*; open
  grids filter `Inprogress=1`). Legacy does have "Open" as *wording*
  derived from the flag in one report expression
  (`IIf([Inprogress]=-1,"Open","Invoice")`, corpus ~kb/05-query-sql.sql
  572 / kb/08 O7) — but never as a stored status.
- **New-WO form**: `addwo8.png` shows the Add-New-Work-Order flow
  landing on the Work Order Detail form with the Status combo present
  and a freshly created WO sitting on `Estimate`.
- **ERRS stored set** (`db/portable-v1.sql` 397, live dev DB):
  `ck_work_order_status IN ('open','in_progress','waiting','completed',
  'invoiced','closed','void')`, plus `legacy_status varchar(40)`.
  Live shop-363 distribution: completed 14818, invoiced 86, open 36,
  in_progress 18 (11 `In Work` + 7 `Completed`-reopens), void 9,
  waiting 5. `AutosImport` maps `Completed`(+Inprogress)→
  `in_progress|completed`, `In Work`→`in_progress`, `On Hold`→
  `waiting`, and rejects every other legacy status (Estimate/Invoice/
  Parts Ordered/Wtg on Cust CB/Special Order rows are not imported —
  hence their absence from the live distribution).

## CONFIRMED & FIXED

### 1. WO status grids leaked stored tokens instead of legacy wording

- **Bug**: every WO surface rendered the raw token — open grid
  (`open-tickets.html`), closed list (`list.html`), closed htmx rows
  (`closed/rows.html`), the detail lock message (`detail.html`), the
  estimate document (`estimate.html`). Legacy renders human wording
  ("In Work", "On Hold", "Completed", "Invoice"); ERRS showed
  `in_progress` / `waiting` / `completed` / `invoiced`. This is
  Jesse's complaint.
- **Root cause**: ERRS stores machine tokens (schema CHECK) but
  templates displayed them verbatim; legacy stored the wording itself.
- **Fix**: one shared formatter, `net.errs.internal.workorder.WoStatusLabels`
  (`label(token)`; label source of truth stays the engine status set,
  `WorkOrderService.statusOptions()`, so no template re-implements the
  mapping; unknown tokens render as-is like legacy raw text). All five
  render sites consume it through `T(net.errs.internal.workorder.WoStatusLabels).label(...)`.
- **Commit**: `1cc77ca` fix(wo-status): render legacy status wording in
  every WO grid (fx-wo-status-parity).
- **Regression test**: `src/test/java/net/errs/internal/workorder/
  WoStatusDisplayTest.java` — RED first (all 5 rendering tests failed
  against current code), then green. Covers open grid, closed grid,
  closed htmx rows, detail lock message + combo option wording,
  estimate document, and a formatter unit mapping for every stored
  token.
- **Live check** (dev-profile instance, port 8092, killed by PID):
  open grid renders only `In Work`/`On Hold`/`Open` cells; closed grid
  only `Completed`/`Invoice`; detail combo options and the lock message
  carry wording; zero raw tokens on any WO surface.

### 2. Status column filter/sort ran on tokens, not on the shown wording

- **Bug**: the ListGrid Status column filter/sort SQL was `w.status`
  (token) in `OpenTickets.columns` and `WorkOrderViewService.closedColumns`.
  The legacy open-WO grid has a per-column "Search Status" box over the
  *stored human text* (screenshot); filtering ERRS by "In Work" or
  "On Hold" matched nothing.
- **Fix**: `WoStatusLabels.sqlExpr(ref)` — a CASE projection of token →
  legacy wording built from the same engine status set — now backs the
  Status column SQL in both grids, so filter and sort agree with the
  rendered cell.
- **Commit**: `9f31ccf` fix(wo-status): Status column filter/sort match
  the legacy wording projection (fx-wo-status-parity).
- **Regression test**: `openGridStatusFilterMatchesLegacyWording` was
  RED pre-fix (`f_status=In Work` returned no rows), green post-fix;
  `closedGridStatusFilterMatchesLegacyWording` guards the closed-side
  projection semantically (see SUSPECTED 1 for why it cannot go red
  there).

## CONFIRMED, NOT FIXED (product-shaped → HANDOFF)

1. **New-WO default status.** Legacy freshly added WOs sit on
   `Estimate` (addwo8.png); ERRS creates `open`
   (`WorkOrderService.createWo` hardcodes `'open'`) and `new.html`
   carries no status control (the legacy combo lives on the detail/edit
   form, which ERRS mirrors on the detail page). Changing the create
   default or adding a create-time combo is a stored-value/product
   decision — Jesse's call. No migration or default change made.
2. **Status set mismatch, both directions.**
   - ERRS-only stored values: `open` (legacy open = `Inprogress` flag),
     `closed` (legacy closed = flag 0 with Status staying
     `Completed`/`Invoice`), `void` (legacy hard-deletes open WOs).
   - Legacy-only values with no ERRS stored equivalent: `Estimate`
     (estimates are their own module), `Parts Ordered`,
     `Wtg on Cust CB`, `Special Order` (importer rejects them;
     `statusOptions()` documents folding into In Work / On Hold).
   Aligning the stored set would migrate 15k+ imported rows —
   explicitly out of bounds without a HANDOFF note. Not done.
3. **Reopened-WO wording.** Legacy reopen keeps Status text stale
   (`Completed`) while the flag flips; ERRS reopen sets `open` and the
   importer maps `Completed`+Inprogress → `in_progress`. The 7 live
   `in_progress`/`legacy_status=Completed` rows therefore display
   "In Work" where the legacy open grid would show "Completed".
   Displaying per-row `legacy_status` instead of the live status is a
   product decision (the legacy grid renders its live Status column,
   so the current fix matches legacy *mechanics*; the staleness is a
   legacy data defect). Jesse's call.

## SUSPECTED

1. **Closed-grid filter parity is unred-able.** Under MariaDB's
   case-insensitive collation the closed-set tokens already LIKE-match
   their wording (`completed`~`Completed`, `invoiced`~`Invoice`,
   `closed`~`Closed`), so the closed-side filter test passes both
   pre- and post-fix; it guards the projection, the open side
   (`in_progress` vs "In Work", `waiting` vs "On Hold") carries the
   red. Confirm by forcing a case-sensitive collation probe if the
   distinction matters.
2. **`estimate.html` Status field source.** The WO estimate document
   renders the WO status (its model comes from `detail()`); the legacy
   estimate document's Status field was not traced (frmWOEstimate
   record source). Mapping it through the formatter is harmless under
   either reading; confirmation = trace the legacy form.
3. **Sort-order consumers.** Post-fix, Status-column sort is alphabetical
   by wording (legacy sorted its stored text). No consumer of token-order
   sorting was found; confirmation = grep of any saved `sort=status:`
   links/bookmarks, none found in templates or tests.

## HANDOFF

- **Jesse (product-shaped stored-value decisions)**: items CONFIRMED,
  NOT FIXED 1-3 above — new-WO default status, ERRS-only `open`/`closed`/
  `void` vs the legacy 8-item combo, reopened-WO wording. No data
  migration was run and none is proposed without a decision.
- **Reports lane (out of domain, `internal/reports/**`)**: report
  families still render raw tokens — `WoAllOpenReport`,
  `WoClosedBalanceReport`, `FinishedJobsReport`, `WoDeletedReport`,
  `RoTotalsReport`, `WoEstRevisionsReport` all select `w.status`
  verbatim. `net.errs.internal.workorder.WoStatusLabels.label()` is
  public and ready for them to adopt.
- **Parallel lane fx-import-labor-types (`AutosImport`)**: no change
  requested. The rejection of unmapped legacy statuses matches the
  mission's known facts; the live distribution confirms no
  `Estimate`/`Invoice` rows landed in shop 363.
- **Shared files**: none touched. No `a2k.css` hunk was needed (no badge
  styling changed), no migration, no shared test infrastructure.

## PRE-EXISTING TEST FAILURES

- None. Full suite under the lock
  (`flock -w 7200 /tmp/errs-tests.lock ./mvnw test`, 2026-12-17):
  **807 tests, 0 failures, 0 errors, 0 skipped — BUILD SUCCESS**,
  including `WoStatusDisplayTest` (8/8) and every other lane's suite.