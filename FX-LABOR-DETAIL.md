# FX-LABOR-DETAIL — expanded WO labor/parts blow-up windows

Queue item: fx-wo-labor-detail-display ("expanded labor detail looks like
ass" — Jesse, Dec 17). Branch `worker/fx-wo-labor-detail-display`,
worktree `/tmp/opencode/wt-fx-wo-labor-detail-display`.

Commits (local only, not pushed):

- `ba5851e` fix(wo-windows): labor blow-up window — wrap descriptions,
  strip hours, fill the dead void, distinct toolbar pair
- `4433a2b` fix(wo-windows): parts blow-up window gets the same treatment
- this report commit

## CONFIRMED & FIXED

### Live-render evidence (pre-fix)

Private dev-profile instance on 127.0.0.1:8092 from this worktree
(integrator keepalives on 8090/8091 untouched), curl on WO 17521
(in_progress, 5 labor + 31 parts lines — a row the view actually
serves):

- `labor-window` Time column rendered `0E-8` — raw `BigDecimal`
  scale-8 interpolation (`decimal(12,8)` column, `${l.hours}`);
  Total rendered `$0.00` off the same raw value.
- `.a2k-grid td { white-space: nowrap }` (a2k.css) kept every
  description on one line: 1334-char descriptions (probe: WO 17618)
  forced a horizontal scroll instead of wrapping — the ERRS flavour of
  the legacy cut, where the archived capture
  `autos2000/vm/shots/wo-labor-detail-blowup.png` truncates
  "…TO THIRD GEAR WITHOUT" mid-word over a dead gray void.
- Numeric `<th>`s carried no `num` class (binding convention: both
  `<td>` and `<th>`); labor `<th>Price/Total/Time</th>` and parts
  `<th>Quantity…Ext Price</th>` were plain.
- Toolbar Quick List and Find Labor Type both emitted
  `href="/labor?wo=17521"` — same destination for two buttons.
- The window ended a few rows tall over dead desktop gray (the legacy
  void reproduced): no foot, no fill.
- `parts-window`: raw scale-4 interpolation (`104.0000`, `0.5000`,
  `1.7900`), no `num` on headers, same dead void.

### Legacy citations

- Toolbar pair, corpus `Autos2000-mde-str16.txt` 56909-56914
  (popup 1303870276): `Find Labor Type` = `acFindLaborType`
  (→ frmLaborTypeSearch, also 86931/87228), `Labor Type Quick List` =
  `acViewLaborType` / `acLaborQuickList` (36111-36114). The
  frmWODetail menu parity in `detail.html` already maps
  Find Labor Type → `/labor` and Labor Type Quick List →
  `/reports/view/labor-type-list` (pinned by
  `WorkOrderMenuCaptureTest.wiredItemsCarryTheirErrsDestinations`).
- Parts pair, corpus 57002-57009: `acFindPart` (frmPartsSearch) vs
  `acSearchParts`/`acPartsQuickList`; the ERRS menu collapses all
  parts browse/search items onto `/parts` (detail.html 77-87).
- Captures: `wo-labor-detail-blowup.png` (truncated yellow row + dead
  gray), `partsblowup.png` (maroon header band, yellow add-row cell,
  dead white void).

### What changed

`labor-window.html` + `parts-window.html` (owned outright) and additive
rules in `errs-workorder.css` (new classes only; a2k.css and shared
fragments untouched per CONVENTIONS §1):

- `td.wo-desc`: `white-space:normal; overflow-wrap:anywhere;
  max-width:34em; vertical-align:top` — full descriptions wrap at a
  sane width, no mid-word cut; labor description keeps the `a2k-hl`
  highlight convention (theme class, never inline neon).
- Hours/quantity via `stripTrailingZeros().toPlainString()`; hazard/
  core/cost/retail/ext and price/total via
  `#numbers.formatDecimal(v, 1, 'COMMA', 2, 'POINT')`; `num` on both
  `<td>` and `<th>` for every numeric column. Hours × rate = total
  row context kept verbatim.
- Dead space: `wo-line-pad` shell classes let the window and the
  gridwrap (sheet surface) fill the desktop down to the statusbar —
  the Access datasheet convention instead of dead gray — and a
  `tfoot` line-count foot ("5 labor lines" / "31 part lines") grounds
  the datasheet. Pages switched to the shared `responsiveHead`
  fragment (precedent: `labor-reminders.html`, `estimate-revisions.html`)
  so `errs-workorder.css` is linked; no fragment edit.
- Toolbar pair wired distinctly: Quick List →
  `@{/reports/view/labor-type-list}` (legacy acLaborQuickList /
  acViewLaborType type-list report), Find Labor Type →
  `@{/labor(wo=…)}` (legacy acFindLaborType → frmLaborTypeSearch; the
  `wo` param keeps the Add-to-WO rows scoped). Titles/comments cite
  the corpus commands.
- No controller change: both window routes and their model were
  already sufficient; the toolbar fix was template-side.

### Tests

- `WorkOrderLineWindowTest` (new, dev profile, fixtures planted per
  test and deleted in `cleanUp` including the no-cascade
  `work_order_labor`/`work_order_parts` children): RED first —
  3 failures against the pre-fix render (wo-desc class, stripped
  hours, distinct toolbar hrefs all absent); GREEN after the fix
  (3/3).
- Full suite under `flock /tmp/errs-tests.lock`: **816 tests,
  0 failures, 0 errors** (2026-12-17). No pre-existing failures.
- Live re-verify: resources synced into `target/classes`, curl on
  8092 shows `a2k-hl wo-desc` cells, `>0<` hours, `$0.50/$1.79/
  $186.16` money, `5 labor lines` / `31 part lines` feet, split
  toolbar hrefs, `errs-workorder.css` linked.
- Private instance stopped by terminating the PID listening on 8092
  (`ss -ltnp`), wrapper exited with it; 8090/8091 verified still up.
  Log: `~/.hermes/cache/scratch/opencode/errs-8092.log`.

## CONFIRMED, NOT FIXED

- **Blow-up `Print Order` stays disabled.** Legacy
  `acPrintLaborOrder`/`acPartsPrintOrder` have an ERRS surface
  (`/workorders/{id}/print-order?kind=labor|parts`, linked from the
  frmWODetail menu and pinned by `WorkOrderMenuCaptureTest`), yet both
  blow-up toolbars carry an inert span titled "per-WO … print order
  not implemented in ERRS (kb/13 delta)". The mission scoped the
  toolbar fix to the Quick List/Find pair; flipping a disabled
  chrome button is a product call — see HANDOFF.
- **Parts window lacks the legacy `Installer` (mechanic) column**
  present in `partsblowup.png`. The data would come from
  `WorkOrderViewService.partsWindow` (no `employee_id` select), which
  is outside this lane's domain; adding a column is a parity decision.
- **No separate labor/parts "second surface" was created.** Legacy
  frmLaborTypeList vs frmLaborTypeSearch collapse onto one ERRS
  `/labor` grid (search controls + wo-scoped Add rows); the blow-up
  pair now points at the two established destinations instead
  (report vs search), which is the maximum distinct wiring available
  without a new template outside this domain.

## SUSPECTED

- **`COALESCE(w.actual_hours, w.estimated_hours)` prefers a zero
  actual.** Probe: WO 17618 labor rows carry estimated 2.0 with
  actual 0.0, so the blow-up shows Time `0` and Total `$0.00`.
  Unconfirmed whether legacy frmWorkOrderLabor binds estimated when
  actual is zero; confirming needs the legacy form's control source
  or kb/08 on the labor line field precedence. The view service is
  outside this lane, so nothing was changed.
- **The sheet-fill dead-space fix is DOM/CSS-verified only**
  (classes + curl), not pixel-verified: this lane has no browser
  capture step. A browser screenshot on a running instance (flex
  column fill + sticky headers under a tall grid) would confirm the
  rendered geometry, especially the native dark theme.

## HANDOFF

- **Print Order button**: decide whether the blow-up toolbars link to
  the existing `/workorders/{id}/print-order?kind=…` surface or stay
  inert; the current disabled title ("kb/13 delta") is stale against
  `WorkOrderMenuCaptureTest`. Template-only change if enabled.
- **CSS cache-bust**: the new `errs-workorder.css` rules ship under
  the shared `responsiveHead` link's fixed `v='20261212-2'`;
  integrator should bump the version string at integration
  (precedent `b56db59`). Shared fragments/a2k.css were not touched.
- **Parts Quick List / Find Part** intentionally share
  `/parts?wo=…`: legacy `acFindPart` and `acSearchParts`/
  `acPartsQuickList` both collapse onto the ERRS parts search, the
  mapping the frmWODetail menu already carries. Documented in the
  template comment; a second parts surface would be new work.
- **Line-count foot** is a display aggregation over the rendered
  rows (`#lists.size`), not an engine total — CONVENTIONS §1 bars
  template-side accounting totals; an engine-sourced WO labor/parts
  total would need a `WorkOrderViewService`/controller change.
- **Installer column** (see CONFIRMED, NOT FIXED) needs
  `WorkOrderViewService.partsWindow` to select the employee; owner
  lane for that service.
- **H2GridSqlCompatTest**: no new shared SQL was introduced
  (template/CSS-only changes), so no extension was needed.
- Shared-state note: the RED run's first cleanup attempt hit the
  no-cascade FKs and left orphan `WLW*` fixtures in `errs_db_2`;
  they were deleted manually and the test now removes
  `work_order_labor`/`work_order_parts` children before the WO.
