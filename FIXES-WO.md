# FIXES-WO.md — QA fix-wo campaign report

Scope: Work Orders module QA feedback (5 items) + bug-class second pass.
Domain ownership honored: changes confined to `engine/workorder/**`,
`internal/workorder/**`, `templates/internal/pages/workorder/**`, and
their tests. No DDL; no bulk-mutating imported history (shop 363,
`errs_db_2` @ 127.0.0.1:33080). Money stays engine-owned; errors via
`ErrsException` (Validation→400, State/Duplicate→409, Invariant→500).

Verification: curl matrix against the private instance on port 8092
(dev profile: permitAll, CSRF off, loopback-only), direct SQL for data
claims, full suite under `flock -w 7200 /tmp/errs-tests.lock
./mvnw test` — **398/398 green, zero failures**. Intermediate commit
trees (f97557d, 2dc962f) compile-checked in scratch worktrees.

## CONFIRMED & FIXED

### Item 1 — WO detail toolbar end-to-end + closed-WO locking (commit f97557d)

Baseline (curl, closed WO 18393 = number 18282, status `invoiced`):
assign/vehicle returned **302** (silent no-op/misleading), over-balance
payment returned **500** (`ErrsException$Invariant: allocation 10
exceeds remaining balance 0.00 of invoice 17885`), and an `updateWoEdit`
probe **NULLed stored dates** (absent keys wiped columns).

Fixes:
- **Engine gating** (`WorkOrderService`): `assignTechnician`,
  `changeVehicle`, `updateWoEdit` require an editable status
  (open/in_progress/waiting) via `requireEditable(lockWo(...))` →
  State (409) on closed WOs, never a silent write. Line adds
  (`addLabor`/`addPart`/`addSublet`/`addCharge`) already gated.
- **Text-only notes stay editable** on closed WOs (complaint,
  recommendations) — established `EnginePortableTest`/
  `EngineOnboardingTest` contract.
- **Controller pre-gates** (`requireEditableWo`) on punch/addLabor/
  addPart so a closed WO never runs pricing lookups or time entries
  before the lock check (avoids a misleading pricing Validation 400).
- **Payment balance guard** (`postPayment`): pre-checks the invoice
  balance — rounded to cents, the same basis `ArService.allocateOne`
  compares (ArService is outside ownership) — and rejects over-payment
  with Validation + balance context instead of the Invariant 500.
- **updateWoEdit form-presence semantics**: a key ABSENT from the
  submitted form keeps its stored value; present-but-blank clears the
  column; an empty form is a no-op. Dynamic SET clause. This kills the
  absent-key-wipe bug class.
- **Template** (`detail.html`): structural/header forms (assign, punch,
  vehicle, edit) render only while `linesEditable`; a locked status
  shows an explanatory caption; text forms remain.

Post-fix matrix (curl, 8092), closed 18393: assign/punch/edit/vehicle/
labor/parts/sublets/charges → **409**; complaint/recommendations →
**302**; payment over-balance → **400** (with balance context); payment
negative → **400**. Open 18397: assign/edit/vehicle/labor/parts(with
description) → **302**; parts without description → **400**; payment on
a WO without invoice → **400**.

Tests: `WorkOrderLockTest` (2: engine gating + partial-form contract),
`WorkOrderPaymentGuardTest` (2: 400 over-balance / 302 in-balance,
self-cleaning fixtures).

### Item 2 — Closed list on shared grid (commit d28ee11, main history)

`ClosedWorkOrderService` builds on `ListGrid`; page size clamps 1–500.
Covered by `WorkOrderClosedGridTest` in the 398-test suite. Verified
green this session; no further change needed.

### Item 3 — /workorders = open WOs only (commit 2dc962f)

Legacy opened TWO windows: "Open Workorders" (owo*.png, no tabs,
frmOpenWOSearch) and "All Open Tickets" (opentickets.png, three tabs).
ERRS had collapsed them into one tabbed `/workorders` (h1 "All Open
Tickets").

Fixes:
- `/workorders` renders the open-WO list only (`showTabs=false`, title
  "Open Work Orders"); every listed row holds an editable status.
- `/workorders/tickets` renders the tabbed All Open Tickets window
  (Open Work Orders / Open Estimates / Unpaid Counter Sales).
- Old `/workorders?tab=counter|estimates` links **redirect** (302) to
  the tickets window (estimates lands on `/estimates`); unknown tabs
  stay Validation (400). Old external links keep working.
- `open-tickets.html`: title from the model; tab nav hidden when
  `showTabs=false`; search/pagination actions target the right window
  per tab. `/estimates` keeps rendering the shared template WITH tabs
  (`EstimatePageController` is outside ownership — template change is
  additive: tabs render whenever `showTabs` is unset).
- `splash.html` + `menu()` (nav contributor): "All Open Tickets" and
  "Over the Counter Sales" point at `/workorders/tickets`; the five
  duplicate `/workorders` links are disambiguated (rendered-page link
  census verified: splash nav + menu() nav each contribute their set).

Tests: `WorkOrderRoutingTest` (6: window shapes, redirects, tab
validation, estimates template sharing).

### Item 4 — paid/unpaid filter diagnosis (no code change needed)

Filter logic: latest invoice total vs allocated amount. SQL-verified
against shop 363: **14,557 paid / 432 unpaid / 0 without invoices**;
`?paid=unpaid` returns exactly the 432 rows. Data matches logic — the
filter is correct. Two imported-history anomalies documented below
(not bulk-mutated per QA constraint): **273 issued invoices with
zero totals** and **2 over-allocated invoices**.

## CONFIRMED, NOT FIXED

- **Item 5 — leaked DB PKs on WO detail**: audit found nothing to fix.
  `refId` PKs exist in the view model but are used only for hrefs and
  form values; every rendered surface shows business identifiers (WO
  number, part number/title, vendor, mechanic). Parts/labor windows
  resolve PKs to `part_number`/title/vendor/mechanic; `payment.html`
  shows the WO number and gates the pay form on `payable`. Documented,
  no restructure.
- **273 zero-total issued invoices + 2 over-allocated invoices**
  (imported history): confirmed real, deliberately not fixed — the
  no-bulk-mutation constraint applies, and both the filter logic and
  the new payment guard handle them correctly.

## SUSPECTED

- `CannedJobsService.copyToWorkOrder` copies lines one transaction at
  a time (each `add*` is its own `db.inTx`): a mid-copy failure leaves
  earlier lines written. Pre-existing, outside the QA items; legacy
  atomicity unverified.
- `detail.html` Exit → `/workorders`: lands on the open-WO window even
  when the detail was opened from All Open Tickets. Defensible (legacy
  Exit returned to the open-WO window), but the live-shot behavior for
  tickets-opened details was not re-verified.
- `updateWoEdit` form-presence semantics are a contract change: a
  caller must submit a key (even blank) to clear a field. No other
  callers found; `EngineWorkOrderTest.updateWoEditRejectsMalformedFormAsValidation`
  still passes.

## HANDOFF

- **NavigationPrefetch** (`common/web`, outside ownership): PATH regex
  does not cover `/workorders/tickets` — prefetch-only impact; the
  window works without prefetch. Extend the regex
  (`/workorders(?:/splash|/tickets|/closed|...)`) if prefetch coverage
  matters.
- **EmployeesService.punch** (outside ownership) is ungated; the WO
  toolbar gate lives in `WorkOrderPageController.punch`
  (`requireEditableWo`). If punch gains non-WO callers, gate it at the
  service.
- **ArService.allocateOne** (outside ownership) still raises Invariant
  on over-allocation for other callers; the WO payment path pre-checks
  the balance first.
- **canned/splash.html** "Return to Work Orders Menu" → `/workorders`
  (`internal/canned`, outside ownership): arguably should point at
  `/workorders/splash`; left as-is.
- **Fixtures restored**: 18393/18397 probe mutations repaired and
  SQL-verified (assigned_employee_id/complaint/recommendations NULL,
  zero lines/time entries, tax 0.000000). Guard-test journal/payment
  leftovers cleaned (0 rows).
- **app-8092.log** is untracked (runtime log; `.gitignore` is outside
  ownership, so it was not added).
- **Legacy snapshot for anomaly tracing**: the imported-history
  anomalies (273 zero totals, 2 over-allocations) come from
  `~/git/autos2000/tools/import_history.py` (mdb-export quoted-TSV
  import, default shop "HIST snap20"); its snapshot
  `/tmp/opencode/snap20.mdb` is not currently on disk, so tracing
  individual anomalous rows back to legacy source needs the snapshot
  re-obtained first.
- Private instance on 8092 left running (dev profile); sessions on
  8094 (wt-fix-rpt) and 8095 (wt-fix-misc) untouched.

## Second-pass audit (same bug classes across the WO module)

- **Ungated mutations**: `complete`/`reopen`/`reclose`/`deleteOpen`
  carry their own status gates (State); canned `copyToWorkOrder` is
  covered by the engine line gate (first line fails before any write);
  sublets/charges rely on the engine gate (no misleading controller
  pre-steps); complaint/recommendations are text-only by contract.
- **Invariant escapes**: only the payment over-allocation found (fixed
  by the balance pre-check). Charge kind/amount, part quantity, and
  labor hours were already entry-validated.
- **Absent-key wipes**: `updateWoEdit` fixed; every other POST handler
  is single-field or full-form by design.
- **NOT NULL entry validation**: all four line tables (`work_order_labor`/
  `_parts`/`_sublets`/`_charges`) carry a NOT NULL `description` that
  none validated — a null description escaped as Invariant (500). Each
  `add*` now rejects null with Validation (400); empty descriptions
  stay legal (the toolbar submits `""`). Found by the end-to-end open-WO
  probe (parts POST without a description → 500). Commit e0baca1,
  tests `WorkOrderLineInputTest` (2).

## PRE-EXISTING TEST FAILURES

None. Full suite 398/398 green (including 12 new tests across
`WorkOrderLockTest`, `WorkOrderPaymentGuardTest`,
`WorkOrderRoutingTest`, `WorkOrderLineInputTest`).

## Commits (branch `worker/fix-wo`, local only — never pushed)

| Commit | Content |
|---|---|
| d28ee11 | Item 2 — closed list on shared grid (pre-existing in main history) |
| f97557d | Item 1 — closed-WO toolbar locking + payment balance guard |
| 2dc962f | Item 3 — two-window routing split |
| e0baca1 | Second pass — line description entry validation |
| (final) | This report |
