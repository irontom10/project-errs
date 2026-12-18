# FX-WO-EDIT.md — fx-wo-edit-own-page

Lane: the "Edit Current Workorder" panel leaves the WO detail for its
own page. Branch `worker/fx-wo-edit-own-page`, worktree
`/tmp/opencode/wt-fx-wo-edit-own-page`, base `c4883e3`. Commits:
630f763 (fix), this report last. No schema change — the field subset
was already schema-backed.

## Surfaces probed

- **Legacy research copy** (`~/git/autos2000`):
  - Corpus `kb/corpus/Autos2000-mde-str16.txt`: 56979-56980 — the WO
    form menu's **Edit Work Order** item is
    `MenuRunCommand("acEditWorkOrder")`, i.e. the same command the
    frmWODetail toolbar button runs; the dialog is frmWorkordersEdit,
    opened as a separate window from frmWODetail.
  - frmWorkordersEdit anchors: 882 (form), 3058/3061/3064 (subforms
    lstEstRevisions, frmWOSafeSub, cboEmployeeID), 3004/3088
    (tblWOSafe/tblWOSublet subforms), 34700 (tblWOEstRev query keyed
    on `frmWorkordersEdit!WorkorderID`), 35177 (form definition).
  - `vm/shots/tax1.png` (the Edit Current Workorder dialog the panel
    mirrored) + `vm/shots/wo-edit-legacy-*.png`.
- **ERRS** (read): detail.html (the panel at former lines 691-744, the
  toolbar band, the Canned Jobs menu anchor), `WorkOrderPageController`
  (detail GET + the pre-existing POST `/workorders/{id}/edit`),
  `WorkOrderService.updateWoEdit` (line 704, partial-form contract),
  `WorkOrderViewService.detail`/`odometers` (the ISO `%Y-%m-%d` date
  feed for the edit inputs), the titlebar/recnav/statusbar fragments,
  `ExitLinkAdvice` (depth rule: /workorders/{id}/edit exits to
  /workorders), `payment.html` as the dialog-window page pattern,
  `WoStatusLabels`, the `wo-edit-fields` CSS rule in
  errs-workorder.css (scoped `.wo-page` — the new page reuses the
  scope via `responsiveHead` + `body.wo-page`; no CSS change).
- **Tests** (read/extended): WorkOrderEditPageTest (new),
  WoStatusDisplayTest (lock-caption pin), WorkOrderLockTest (engine-
  level updateWoEdit pins — untouched, still green),
  WorkOrderMenuCaptureTest (menu item text pins — still green),
  CannedWoSelectTest, RecordNavPageTest, NavigationPrefetchTest.
- **Live probe**: private instance on 8093 (dev profile, loopback)
  from this worktree; 8090/8091 integrator-owned, untouched; instance
  stopped after the probe (port verified down). Imported WO 25916
  (read-only — no fixture rows planted on the dev DB).

## CONFIRMED & FIXED

- **630f763** fix(wo-edit): **GET `/workorders/{id}/edit`** is a new
  route on `WorkOrderPageController` rendering
  `templates/internal/pages/workorder/edit.html` — the legacy
  frmWorkordersEdit dialog as its own page (acEditWorkOrder parity,
  corpus 56979-56980). The page carries:
  - the schema-backed field subset verbatim from the panel
    (salesTaxRate, taxExempt, receivedAt, requiredAt, completedAt,
    odometerIn, odometerOut, poNumber — ISO dates for the
    `type="date"` inputs), the kb/13 delta caption for the legacy
    columns without an ERRS home, the **Update** button POSTing to the
    **existing** `POST /workorders/{id}/edit` (handler untouched —
    `updateWoEdit` partial-form contract preserved, WorkOrderLockTest
    green), and the disabled **Set New Reminder** affordance;
  - shared chrome: titlebar `tb('Edit Work Order ' + ${number})`,
    recnav (`recBase/recPrev/recNext`), statusbar, and a Close toolbar
    button back to the WO detail (the dialog's exit contract;
    ExitLinkAdvice independently resolves titlebar Exit to
    /workorders per the depth rule);
  - the `linesEditable` lock gate with the legacy wording
    ("This work order is not editable in status <label>.") — closed WOs
    render no form and the engine still answers the POST with 409.
  **detail.html**: the Edit Current Workorder panel is removed; the
  **Edit Work Order** toolbar button (caption `Edit`/`View` per
  linesEditable) and the Work Order menu's **Edit Work Order** item
  both route to `/workorders/{id}/edit` — legacy ran the same command
  (acEditWorkOrder) from both surfaces. The toolbar div id
  `wo-editform` is renamed **`wo-toolbar`** (the id named the removed
  edit form; the Canned Jobs menu's "Use a Canned Job" anchor keeps
  resolving, repointed to `#wo-toolbar` — this closes the FX-CANNED-WO
  HANDOFF item "detail.html menu-bar anchor (#wo-editform) —
  integrator may repoint/remove").
  **WoStatusDisplayTest**: the lock-caption pin
  (`detailLockMessageAndStatusComboUseLegacyWording` →
  `editLockMessageAndDetailStatusComboUseLegacyWording`) re-points to
  the edit page, where the caption moved with the panel; the detail
  page keeps its status-combo and token-leak pins.
- Verified: `WorkOrderEditPageTest` **RED 4×405** (no GET route) →
  **GREEN 4/4** (field subset + chrome, Update round-trip through the
  existing POST with row + re-render + detail visibility checks,
  closed-WO lock + 409, record-nav on both pages). 110-test sweep of
  the workorder package + RecordNavPageTest + NavigationPrefetchTest +
  CannedWoSelectTest: green except the pre-existing openWoGrid
  failure. Full suite under the lock: **870 run, 2 failures + 2
  errors** — all four proven pre-existing at base (see below). Live
  8093 probe on WO 25916: titlebar "Edit Work Order SUB-GRID-…", the
  field subset, Update, Set New Reminder, recnav Previous record,
  Close → /workorders/25916; detail page shows both entry-point links
  (×2 `href="/workorders/25916/edit"`), `#wo-toolbar` anchor resolves,
  panel gone (only the explanatory comment remains).

## CONFIRMED-NOT-FIXED

- **Set New Reminder stays disabled** — kb/13 delta carried over
  verbatim (legacy needs a maintenance-plan picker absent from the
  shot). Unchanged by the move.
- **Legacy dialog fields without an ERRS column** (Alt Customer,
  Service Writer, Sales Tax Rate 2, Labor Tax Rate / 2, Labor
  Discount, Discount Amt, Warranty WO, Do Not Print) stay undocumented-
  disabled per the carried-over kb/13 delta caption.
- **The frmWorkordersEdit subform surfaces were not rebuilt** — see
  HANDOFF: sublets render on the WO detail, estimate revisions and
  safety inspection have their own pages already; the task scoped this
  lane to the header-field dialog only.

## SUSPECTED

- **`EngineReportsCustomerSelectorTest` 10000-row cap errors are
  cumulative-population/order dependent** — the shared disposable DB
  crosses the population cap late in the suite run, and the two errors
  appear identically at base. Not chased (the cap lives in the shared
  reports query, outside this lane).
- **The edit page renders without the module menubar** (dialog-window
  pattern, per payment.html) — faithful to the legacy separate window,
  but if Jesse expects the menubar on routed pages, the fragment
  insertion is one line. (Product question in HANDOFF.)

## HANDOFF

- Product decisions (never unilateral):
  1. **Both** legacy entry points (toolbar button + Work Order menu
     item) now open the edit page — legacy ran the same command from
     both. Confirm Jesse wants both wired (or only one).
  2. **The `#wo-lines` anchor lost its two links** — the parts/labor
     lines section was the old "Edit Work Order" jump target; it
     remains on-page content with no anchor link. Confirm no separate
     "lines" jump is wanted.
  3. **Browser-tab page vs modal**: the legacy dialog was a separate
     window; ERRS renders a full window page (Close → detail). Confirm.
  4. **Exit control**: titlebar Exit resolves to /workorders (module
     root, ExitLinkAdvice depth rule); the Close button covers the
     parent WO detail. Confirm the split is wanted.
- Follow-up gaps (legacy four-tab coverage, per task scope):
  - **Sublet charges** — render on the WO detail (not rebuilt here).
  - **Estimate revisions** — own page at
    `/workorders/{id}/estimate-revisions`; legacy keyed them on
    frmWorkordersEdit (corpus 34700) — cross-link from the edit page
    if Jesse wants the dialog's revision list reachable from there.
  - **Safety inspection** — own page at
    `/workorders/{id}/safety-inspection` (legacy frmWOSafeSub hung off
    frmWorkordersEdit, corpus 3061); same cross-link question.
- Out-of-domain notes:
  - `WoStatusDisplayTest` re-point is inside this lane's declared
    tests (the caption moved with the panel); no other test or CSS
    file referenced `wo-editform`/`#wo-lines` beyond what is recorded
    here.
  - The toolbar id rename closes the FX-CANNED-WO report's HANDOFF
    anchor item (integrator note).
  - `WorkOrderLockTest` (engine-level) and the partial-form contract
    of `updateWoEdit` are untouched; the POST route is unchanged.

## PRE-EXISTING FAILURES

Suite under `flock -w 7200 /tmp/errs-tests.lock`: **branch 870 run, 2
failures + 2 errors**; base `c4883e3` full-suite run in a throwaway
worktree: **866 run, the same 2 failures + the same 2 errors** (+4 =
this lane's new tests). All four pre-existing and unrelated:

- `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`
  ("planted Cash tender is inside the bucket") — failure.
- `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142`
  ("open grid must render the legacy wording, not a token") —
  failure.
- `EngineReportsCustomerSelectorTest.completePopulationMatchesSql
  GroundTruth:211` ("Customer population exceeds 10000 rows") —
  error.
- `EngineReportsCustomerSelectorTest.notseenPopulationIncludes
  NeverServed:154` (same Validation) — error.

The two cap errors were not in the earlier base notes (which listed
only the two failures); the base full-suite run proves them pre-existing
(cumulative population in the shared run crosses the 10000-row cap
before these classes execute). Everything else green, including the
110-test workorder sweep, CannedWoSelectTest (5/5), RecordNavPageTest
(2/2) and NavigationPrefetchTest (3/3).