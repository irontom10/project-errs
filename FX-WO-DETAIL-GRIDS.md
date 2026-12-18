# FX-WO-DETAIL-GRIDS — inline WO parts/labor grids + equal-height info panels

Lane: `worker/fx-wo-detail-grids-display` · Queue item: fx-wo-detail-grids-display ·
Date: 2026-12-17 · Domain: the INLINE parts+labor section of
`workorder/detail.html` and the frmWODetail info-panel row, plus
additive CSS in `a2k.css` / `errs-native.css` and one new regression
test. Display-only lane: no data, no import mappings, no Java changes.
The blow-up windows (`labor-window.html` / `parts-window.html`) were
already fixed by the fx-wo-labor-detail-display merge (4433a2b) and were
NOT redone.

## Headline

**Seven display-parity defects confirmed and fixed** (Jesse Dec 17
re-flag; captures `vm/shots/wo-detail-parts-labor-inline.png` and
`vm/shots/wo-18386-detail-panels.png`): vertical letter-by-letter Hours
header, the ~18-line description wall, mismatched stacked grids,
flat expanded-detail buttons, action buttons living inside the tab
styling, heavy empty space around the empty parts pane, and ragged
info-panel heights. Every fix is template markup + additive scoped CSS;
the shared column rhythm, the three-line clamp, the equal-height panel
stretch and the action-switcher separation are pinned by
`WorkOrderDetailGridsDisplayTest` (3/3 green) and verified by geometry
probes over headless chromium (CDP) against the live dev instance.
Full suite under the lock: **846 tests, 1 failure** — the pre-existing
banking-lane `BankingReportsTest` assertion (fails class-alone; this
lane touches no banking surface).

## Work items, before/after evidence

### 1. Hours header wrapped vertically letter-by-letter — FIXED (`7b3deb4`)
Before: capture shows `H / o / u / r / s` stacked one letter per line.
Cause: auto table layout sized the numeric column to its content
(minimum width) and `errs-workorder.css` lets `th` wrap
(`white-space:normal`), so "Hours" broke per letter.
After: both inline tables carry `wo-lines-grid`; `table-layout:fixed`
with fixed widths on columns 1/3/4/5 and `thead th { white-space:nowrap }`
(additive, scoped `.wo-page` rules in `a2k.css`).
Evidence (CDP probe, native theme, WO 18386): the Hours `th` text renders
in **1 line rect**, th width 66px, th height 27px — one line.

### 2. 18-line description wall — FIXED (`d19aa98`)
Before: the inline labor description wrapped into an ~18-line wall that
dwarfs the page and stretches the Hours/Rate/Ext cells.
After: the inline description wraps in `span.wo-desc-clamp`
(`display:-webkit-box; -webkit-line-clamp:3; overflow:hidden`) on BOTH
the parts and labor grids, with the full text on the `title` tooltip;
the blow-up windows keep the full text (the legacy
grid-truncates/blow-up-shows-full pattern from frmWODetail).
Evidence (CDP probe): WO 18190 worst labor row clamps **704px → 48px**
(exactly 3 lines × 16px), `truncated: true`; WO 18386 labor 304px → 48px;
WO 17521 (9 labor lines, longest 175 chars) fits inside 3 lines — the
clamp is a cap, not always active; WO 13531 (113 labor lines) renders
sane. Screenshot `wo-18190-clamp.png` shows the ellipsis on the clamped
rows.

### 3. Mismatched Parts/Labor column schemes — FIXED (`7b3deb4`, shared rhythm)
Before: parts grid (# / Part / Qty / Price / Ext) and labor grid
(# / Labor / Hours / Rate / Ext) stacked with unrelated column widths.
After: one shared rhythm — `wo-lines-grid` fixed widths: `#` 3.5em,
name column absorbs the remainder, qty-or-hours 5.5em, price-or-rate
7.5em, ext 7.5em; numeric cells keep `class="num"` on both th and td.
Evidence (CDP probe): column left edges are IDENTICAL across both
grids — `[24, 66, 619, 685, 775]` for the parts grid and the labor grid
alike on WO 18386.

### 4. Flat expanded-detail buttons — FIXED (`2ef5627`)
Before: "Expanded parts detail" / "Expanded labor detail" read as flat
outline chips glued to the grid.
After: the anchors keep `a2k-toolbtn` (the toolbar button class in both
themes — the class itself landed in `b56db59`) and gain `wo-line-action`
(margin-top 4px breathing room). Evidence (CDP probe): computed
1px button border + 4px top margin on both anchors; screenshots show
gold-bordered buttons with clear button affordance in the native theme.

### 5. Action buttons styled as tabs inside the tab strip — FIXED (`3a48c38`)
Before: "Parts Search / Parts Print Order / Labor Search / Labor Print
Order" rendered inside the `a2k-tabbar` with identical tab styling.
After: each bar wraps its action switchers in `span.wo-tab-actions`:
the group sits behind a 10px gap and renders as full-bordered buttons
(classic: outset border box; native: the toolbar-button gold border
`#bda523`, open action keeps the gold open-state border) while the
content tab keeps its tab styling. The pane-swap JS binds
`button.a2k-tab` at any depth, so the wrapper does not change behavior.
Evidence (CDP probe): actions margin-left 10px, action border
rgb(189,165,35) vs the slate tab border, 4 action buttons across the
two bars.

### 6. Empty-state balance — FIXED (`f0e7a6b`)
Before: heavy empty band around the empty parts pane between the two
stacked grids.
After: "No parts entered." stays (legacy); scoped spacing tuning only —
`.wo-items` gap 8px → 6px, line-section pane padding 6px → 4px vertical,
empty-state row padding compacted. Evidence: rendered WO 18190
screenshot; the empty parts pane no longer leaves a dead band.

### 7. ADDENDUM — equal-height info panels — FIXED (`aec1220`)
Before (capture `wo-18386-detail-panels.png`): Customer Information /
Status / Vehicle Information rendered at ragged content-sized heights.
After: `.wo-page .wo-summary { align-items:stretch }` — the grid row
stretches all three panels to ONE height = the tallest panel's height;
content stays top-aligned, boxes stretch. (The row default
`align-items:start` lives in `errs-workorder.css`, outside this lane's
ownership; the scoped rule outranks it on specificity.)
Evidence (CDP probe, WO 18386 — the exact capture): panel offsetHeights
**[142, 142, 142]**.

## Verification chain

- Private dev-profile instance on port **8092** (checked free with
  `ss -ltn`; 8090/8091/8094 taken), keepalive loop, dev = permitAll +
  Thymeleaf cache off; killed by PID at lane exit.
- **Infrastructure trap found (worth knowing for later lanes):** the
  running `spring-boot:run` instance serves content-hashed
  `/css/<name>-<hash>.css` URLs from a resource store built at startup.
  After editing `a2k.css` / `errs-native.css`, the hashed URLs 404
  until the instance restarts — the first probe run rendered a fully
  unstyled page (a2k + errs-native 404 on new hashes, untouched sheets
  200). `./mvnw process-resources` alone is NOT enough; restart the
  instance (the keepalive loop does it when the forked app exits).
- Curl assertions on the rendered HTML: `class="a2k-grid wo-lines-grid"`
  ×2, `class="wo-desc-clamp"` ×2 with `title=` ×2,
  `<span class="wo-tab-actions">` ×2, `a2k-toolbtn wo-line-action` ×2.
- CDP geometry probes (headless chromium, native theme forced through
  `localStorage errs.theme`): panels [142,142,142]; Hours 1 line rect;
  rhythm identical column edges; clamp 704→48px; action separation
  metrics; screenshots `wo-18386-after.png`, `wo-17521-after.png`,
  `wo-18190-clamp.png` (scratch dir).
- Regression: `WorkOrderDetailGridsDisplayTest` — 3/3 green (markup
  hooks + CSS pins for rhythm, clamp, action separation, panel stretch,
  empty-state spacing).
- Full suite under the lock: `flock -w 7200 /tmp/errs-tests.lock
  ./mvnw test` — see PRE-EXISTING FAILURES.

## Data note

Shop 363 live census (2026-12-17): **20,833 labor lines, 19,566 with
zero actual hours** — the genuine legacy diagnostic write-ups ("no
further repairs performed"); display-only item, data and import
mappings untouched. The dispatch text carries two slightly different
censuses (19,566/21,300 and 20,709/19,847); today's live DB matches on
the zero-hours count (19,566) — the shared dev DB has moved since the
dispatch snapshot. WO 18386 = 1 labor + 1 part line (the panel capture).

## CONFIRMED & FIXED

- `7b3deb4` style(workorder-detail): shared column rhythm + one-line
  Hours header (items 1, 3)
- `d19aa98` style(workorder-detail): three-line description clamp with
  title tooltip (item 2)
- `2ef5627` style(workorder-detail): expanded-detail button affordance
  (item 4)
- `3a48c38` style(workorder-detail): action switchers separated from tab
  styling (item 5)
- `f0e7a6b` style(workorder-detail): empty-state spacing balance (item 6)
- `aec1220` style(workorder-detail): equal-height info panels (item 7)
- `8e699af` style(workorder-detail): regression pin
  (WorkOrderDetailGridsDisplayTest, 3/3)

## SUSPECTED

- **Ext-column headroom:** 7.5em fits "$12,345.67" at 12px native mono
  (≈88px vs 90px column) with margin; an 11-character money cell would
  touch the next cell's padding (nowrap, no wrap). Measured headroom
  only — no defect observed on shop-363 data.
- **Rhythm assumes co-location:** the shared column widths align only
  while both grids sit in the same `.wo-items` column (same container
  width). A future lane moving a grid out of that column would need the
  rhythm class paired with its own width contract.

## HANDOFF

- `errs-workorder.css` is outside this lane's ownership (reads only):
  the row's `align-items:start` default, the `td:nth-child(2)`
  min-width and the pane paddings live there. All overrides here are
  additive scoped rules in `a2k.css` / `errs-native.css`; the panel
  stretch outranks the row default on specificity, so a later edit of
  `errs-workorder.css` will not silently undo it.
- The content-hash resource store restart trap (see Verification
  chain) belongs to whoever owns the dev-run tooling.
- Tab-switch JS binds `button.a2k-tab` at any depth inside the bar —
  the `wo-tab-actions` wrapper is safe for future tab additions; do not
  move panes out of the `[data-section]` direct children or the swap
  breaks.
- Product decision recorded: the clamp is **3 lines** (dispatch said
  ~2–3). Full text lives in the blow-up windows and the title tooltip.
  One value change (`-webkit-line-clamp`) moves it to 2 if Jesse wants.
- Hunk discipline kept for the queued lanes: every detail.html hunk
  stays inside the info-panel row (`wo-summary`), the inline
  parts+labor sections (`[data-section]` blocks) and the tab bars; the
  toolbar/complaint sections and the tail scripts are untouched for
  fx-wo-complaint-hrs-routing and fx-wo-canned-job-workflow.

## PRE-EXISTING FAILURES

Full suite under the lock (`flock -w 7200 /tmp/errs-tests.lock
./mvnw test`): **846 tests, 1 failure, 0 errors**. The single failure is
`net.errs.internal.reports.banking.BankingReportsTest
.bankingFamiliesExecuteOnEmptyAndPlantedData` ("planted Cash tender is
inside the bucket") — rerun of the class **alone** fails identically
(1/1), so it is pre-existing banking-lane state on the shared dev DB,
not suite order and not lane-induced (this lane touches no banking
surface; same family as the banking-lane collision documented by
fx-probe-bill-detail / fx-fix-banking-paytype-cleanup). The workorder
package is clean, including the new `WorkOrderDetailGridsDisplayTest`
(3/3 green class-alone and in-suite).
