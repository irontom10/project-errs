# FX-WO-STATUS-WORDING — open WO grid status wording (queue item fx-fix-wo-status-grid-wording)

Lane: `worker/fx-fix-wo-status-grid-wording`, cut from committed main `5a55a3a`.
Branch commits: `ba78c08` (fix) + this report. No production files touched.

## CONFIRMED & FIXED

**Defect.** `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142` —
"open grid must render the legacy wording, not a token" expected true got false.
The unscoped `GET /workorders` page-1 HTML contains neither `>In Work<` nor
`>On Hold<`.

**Discrimination result: window/ordering (fixture outside the rendered window),
NOT a render defect and NOT assertion shape.**

1. *Render path is correct.* `GET /workorders` is served by
   `WorkOrderPageController.open` (lines 100–117) which renders
   `internal/pages/workorder/open-tickets` — note: NOT `list.html` (that is the
   closed-grid template; the driver facts cited `list.html:51`, which is the
   closed grid's status cell). The open grid's status cell is
   `open-tickets.html:59`, wired identically through
   `T(net.errs.internal.workorder.WoStatusLabels).label(r.status)`. The
   formatter unit test in the same class passes green, and the sibling
   `openGridStatusFilterMatchesLegacyWording` (same page, `f_status` filter)
   is green.
2. *Window/ordering is the cause.* `view.tickets()` opens with
   `OpenTickets.sort` default `number:desc` → `ORDER BY w.work_order_number
   DESC, w.work_order_id DESC` (plain **string** sort, `utf8mb4_unicode_ci`;
   page size 50). Measured on the shared dev DB (read-only): 439 open WOs for
   shop 363 (non-OC, non-deleted); **103 of them sort above `R8SDIP`** —
   letter-prefix fixture backlog from other lanes (`SC*`=68, `SU`/SUB-GRID=35;
   `S` > `R` in the collation). The planted `R8SDIP`/`R8SDWH` fixtures land at
   positions 104–105, permanently outside the 50-row page-1 window. Hence the
   first assertTrue is deterministic red, exactly as driver-verified at base
   `2b0e413`.
3. *Why the siblings are green.* `openGridStatusFilterMatchesLegacyWording`
   narrows the window with `f_status=In Work`, which excludes the open-status
   backlog, so its fixtures fit the page. The closed-grid tests scope with
   `q=R8S` (their comment documents the same pagination trap). The stale class
   javadoc claim "page-1 ordering is work_order_id DESC so the planted rows are
   always in the rendered window" dates from before `15dd680` ("Rebuild All
   Open Tickets …"), which introduced the `number:desc` opening sort.
4. *Assertion shape is fine.* With the window scoped to the fixtures, the
   untouched strict assertions (`>In Work<`, `>On Hold<`, no `>in_progress<`/
   `>waiting<`) pass — the status cell renders the legacy wording through the
   shared formatter with no token leak.

**Fix (test-side, preferred per mission since the render is correct).**
`src/test/java/net/errs/internal/workorder/WoStatusDisplayTest.java`:

- `openWoGridRendersLegacyStatusWording` now scopes the query with
  `.param("q", "R8S")` (same pattern as the green closed-filter test), with a
  comment explaining the window contract. **Assertions unchanged — not one
  weakened**; the token-leak `assertFalse`es stay.
- Class javadoc corrected to document the real window contract (WO # string
  DESC ordering; ambient backlog can push unscoped fixtures off page 1; scope
  `q` to the fixture prefix).

**Commit.** `ba78c08` — fix(workorder): scope open-WO grid status-wording test
window to fixtures with q=R8S (fx-fix-wo-status-grid-wording).

**Regression evidence (red → green), all under
`flock -w 7200 /tmp/errs-tests.lock`:**

- RED, pre-fix, class alone (2026-12-18 01:01 EST): `Tests run: 8, Failures: 1`
  — `openWoGridRendersLegacyStatusWording:142 expected: <true> but was:
  <false>`, reproducing the driver's red exactly.
- GREEN, post-fix, class alone (01:02 EST): `Tests run: 8, Failures: 0,
  Errors: 0`.
- Full suite (01:03–01:05 EST): `Tests run: 874, Failures: 1, Errors: 0` — the
  single failure is the pre-existing `EngineReportsArMktFixTest` below;
  `WoStatusDisplayTest` 8/8 within it.

## CONFIRMED, NOT FIXED

None in domain. The open grid's `number:desc` opening sort and string
collation are intentional (legacy-parity opening sort per `ListGrid.sort`
docs) — the grid is correct; the test's window assumption was stale.

## SUSPECTED

- **Driver-fact corrections (no behavioral impact, noted to prevent confusion
  at merge time):**
  - `ListGrid.numericSort` does **not** exist at base `5a55a3a`; the WO # sort
    is plain string DESC. The discrimination outcome (fixtures off page 1) is
    identical under either sort semantics, since 103 ambient rows outrank the
    `R8SD*` fixtures in both.
  - The open grid's template is `open-tickets.html` (status cell line 59), not
    `list.html` (line 51 = closed grid). Both wire the shared formatter.
- **Fragility class:** any *future* unscoped grid-window assertion in any lane
  is fragile while other lanes' open-WO fixtures accumulate (173 letter-prefix
  open rows currently, growing per verify sessions — the fixture-leak item
  already in FX-CUSTOMER-SELECTOR.md HANDOFF #2). Unconfirmed how fast the
  backlog regrows between cleans.

## HANDOFF (integrator)

1. **Fixture hygiene (open WOs).** Other lanes plant open WOs with no cleanup
   (`SC*`, `SUB-GRID-*`, `DU*`, `ES*` prefixes; 103 currently outrank the
   `R8SD*` fixtures on page 1 of `/workorders`). This is the same global-pool
   growth documented in FX-CUSTOMER-SELECTOR.md §CONFIRMED-NOT-FIXED/HANDOFF.
   A periodic clean of leaked fixture WOs (or per-class cleanup) would make
   every lane's unscoped window assertions robust again.
2. **Stale comments elsewhere:** the closed-filter test's comment ("the closed
   grid sorts WO # ascending") no longer matches
   `WorkOrderPageController.closed`, which opens `number:desc`
   (`f.putIfAbsent("order", "number:desc")`). Harmless (q-scoping works
   regardless), but worth a sweep when comments are next touched. Out of my
   domain (closed-grid lane).
3. **Integrator WIP files:** `WorkOrderViewService.java` / `OpenTickets.java`
   were NOT touched by this lane (no render defect proven there); the parallel
   chat's uncommitted WIP in those files is unaffected by this branch.

## PRE-EXISTING TEST FAILURES

- `EngineReportsArMktFixTest.custSourceDocumentsUnmigratedSourceGap:396`
  ("cust source rows ==> expected: <2> but was: <0>"). Full suite 874/1 under
  the lock; **reproduced alone under the lock** (class alone: same single
  failure), so not a parallel-lane collision from this run. Engine/reports
  domain, unrelated to this lane's test-only workorder change — almost
  certainly ambient customer-source fixture data churn (global `customers`
  pool, see FX-CUSTOMER-SELECTOR.md). Not fixed — out of domain.
- The queue item's own red (`WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142`)
  was itself pre-existing (documented in FX-WO-EDIT.md and FX-BANKING-CW.md at
  bases `c4883e3`/`2b0e413`) and is the finding this lane fixes.
- `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`
  (time-of-day clock-divergence, FX-CUSTOMER-SELECTOR.md) did not fire: the
  full-suite run finished 01:05 EST, outside the 19:00–midnight divergence
  window.