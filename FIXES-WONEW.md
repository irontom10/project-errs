# FIXES-WONEW.md — Jesse round 7: new-WO flow report

Scope: four Jesse-reported items on the new-WO flow (`/workorders/new`
wizard + WO detail part-add). Domain ownership honored: changes
confined to `internal/workorder/**`, `templates/internal/pages/
workorder/**`, the additive `a2k.js` dblclick extension, and one new
page-scoped static script. No DDL/migrations; no shared chrome
CSS/fragments (`a2k.css`, `fragments/a2k/**`); no pricing/vehicles
write paths; no AP/system modules. The engine's pricing and WO
creation contracts are untouched.

Verification: live curl matrix against a private dev instance on
port 8094 (dev profile: permitAll, CSRF off, loopback-only; dev DB
`errs_db_2` shop 363), direct SQL for data claims, and the full suite
under `flock -w 7200 /tmp/errs-tests.lock ./mvnw test` — **498/498
green** (495 baseline + 3 new regression tests). Probe work orders
were deleted after verification; the dev DB is clean of campaign data.

## CONFIRMED & FIXED

### Item 1 — effective customer name in the wizard grid (commit 427c801)

The customer-search grid rendered `first + ' ' + last` for everyone,
so business customers showed their contact person or blanks instead
of the company they trade as.

Fix: `WorkOrderViewService.customerSearch` selects the effective name
with `COALESCE(NULLIF(company_name,''), TRIM(CONCAT(first,' ',last)))`
— the company-preferred expression shared with the AR detail heading
(FIXES-ACCT SUSPECTED#1), matching the kind-conditional name fields
(bc7c957). Dialect-neutral (MySQL + H2). The WO grid collapses to
Name + Phone Number columns (the legacy two-column Name/Company
datasheet predates the business/person split).

**Regression caught during the campaign**: the first pass reduced the
row map to id/name/phone, which silently broke the estimate and
reminder wizards (they render `c.company`/`c.first`/`c.last`);
`CsrfFormTokenTest` hard-failed on it (SpringEL throws on missing map
keys). The row map is now additive: `name` added, raw parts kept.

Live (8094): `q=UPS` → "UPS Albany Gateway" (business); person 291
(NULL company) → `first+last` through the TRIM/NULLIF path;
`/estimates/new` and `/reminders/new` grids unchanged (Company/Name
columns render data, HTTP 200).

### Item 2 — double-click advances the flow (commit c33bf46)

Additive-only extension of the global dblclick listener in `a2k.js`:
rows of `.a2k-grid` **outside** `#errs-list` emit
`errs:rowdblclick` (bubbling, cancellable) after their native clicks
(which already ran the row selection). The shared-list behavior
(`#errs-list tr[data-href]` → navigate) is untouched and `#errs-list`
rows never emit the event.

`new.html` listens on the document: vehicle row (`data-asset`) →
`wo-form.requestSubmit()` (the form gained `id="wo-form"`); customer
row (`data-customer`) → Continue click when enabled. The Continue
button stays as the single-click fallback. a2k.js cache-bust version
bumped `20261212-5` → `20261216-1` in `a2kbase.html` (layout head
only; no fragments/CSS touched — the resource chain's content hash
already guarantees freshness, the bump follows project convention).

Live (8094): served `a2k.js` carries the extension + the `#errs-list`
guard; the wizard page carries `wo-form`, the `errs:rowdblclick`
listener, `requestSubmit()` and `go.click()`, plus the intact
`cs-continue` fallback. A physical double-click needs a browser; the
wiring is verified end to end at the served-asset level.

### Item 3 — new-WO form cleanup, defaults server-side (commit b2d6a93)

Removed from the form: WO number (now `readonly`, system-assigned —
the POST already defaulted blanks), Technician (unassigned), Tax
rate (0), Tax exempt.

**Inheritance discovery**: the removed tax-exempt select
pre-selected the *customer's* exempt status, and the imported history
proves the inheritance is load-bearing — of shop-363 WOs: 8814 of
10208 for exempt customers are exempt vs 25 of 4481 for non-exempt
ones (kb/06: TaxExempt is a per-WO column; kb/08: rate copied at
creation). Dropping the field with the old `Boolean.parseBoolean(null)
= false` would have silently non-exempted 86% of exempt-customer WOs.
So the POST now **inherits**: absent `taxExempt` →
`customers.get(id).taxExempt()`; a submitted value still wins
(`Boolean.parseBoolean` semantics kept for the detail Edit dialog and
API callers). GET `/workorders/new` no longer adds
employees/defaultTaxRate/defaultTaxExempt; the engine is untouched.

Tests: `EngineOnboardingTest.checkReclose` pins the inheritance end
to end (experiment launch, post without taxExempt, WO renders
exempt); new `WorkOrderWizardTaxDefaultsTest` pins absent→inherit,
explicit→override, and the rate-0/unassigned defaults against the dev
DB with per-test cleanup.

Live (8094): wizard for exempt customer 57 renders no
taxExempt/employeeId/taxRate inputs and a readonly WO number; POST
without taxExempt → `tax_exempt=1, rate=0, employee NULL`; explicit
`taxExempt=false` on the same customer → 0 (override wins);
non-exempt customer 291 → 0; the detail page keeps its taxExempt
edit select. Probe WOs deleted.

### Item 4 — part-number auto-fill (commit 6391173)

Legacy parity (kb/07 Parts Blow Up → Find Part → Continue filled the
row from the parts master): new page-scoped script
`wo-part-autofill.js`, loaded by both part-add surfaces (WO detail
parts pane + parts window). On Part # input/change it queries the
**existing** capped parts search (`GET /api/v1/parts?q=`,
`PartService.list` — exact number / prefix / description match, size
cap 500; no parallel surface), picks the exact `part_number` hit and
fills Description.

Deliberate non-decisions (money safety):
- The unit price input is **never filled** — engine pricing
  (`PricingService` contract price / markup matrix, vendor-cost
  resolution, the `wo_part` price snapshot) stays authoritative; a
  prefilled price would bypass it. A shop-maintained list price shows
  as a placeholder **hint** only. Shop 363 has 0 `part_prices` rows,
  so the hint renders blank in dev by design (price levels A–D exist,
  unpriced).
- **No unit auto-fill**: `work_order_parts` — like legacy tblWOParts —
  has no unit column, and all 13,466 dev-DB parts are
  `unit_of_measure='each'`; there is no storage target anywhere.

The lookup is advisory: a failed search never blocks the form post
(manual/non-catalog lines stay typeable). Closed WOs render no add
form, so the script no-ops.

Live (8094): `/api/v1/parts?q=0001` returns the exact hit
("0001"/"SMOKE PUFF LIMITER") before the prefix hit ("0001SENSOR")
with the `prices` map (`{}` in dev); both surfaces serve the script
(HTTP 200, content-hashed URL); closed-WO detail has no partNumber
input.

## CONFIRMED, NOT FIXED

(none — all four reported items are fixed.)

## SUSPECTED

- **Part lookup ignores cross-ref aliases** (kb/06 spec rule: part
  lookup must resolve ANY known number — OEM/manufacturer/SKU — via
  symmetric cross-reference). `PartService.list` and
  `WorkOrderViewService.partSearch` match only `part_number` /
  description; `part_aliases` (AliasRow) exists but neither search
  uses it. Parts module — outside this lane; noted for the parts
  round.
- **List-price hint is dev-invisible** until the shop maintains price
  levels (0 `part_prices` rows for shop 363). The hint path itself is
  exercised only where prices exist; the placeholder fallback is
  verified.

## HANDOFF

- **WO list grids still concatenate name parts**: the workorder BASE
  and OpenTickets.CUSTOMER queries use `company+first+last`
  concatenation (app-wide convention, FIXES-ACCT SUSPECTED#1). Now
  that `customerSearch` carries the effective name, those grids are
  the remaining inconsistency — WO list page, outside the four-item
  lane.
- **Page POST /workorders error-class shift for fake customers**: the
  exempt-inheritance lookup runs `customers.get(customerId)` before
  the engine's `requireRef`, so a nonexistent customerId now answers
  404 (NotFound) where the engine path answered 400 (Validation).
  Consistent with the wizard GET (already 404 on a fake customerId);
  no test pinned the old class (only valid-customer page POSTs are
  tested). Callers depending on 400 for this shape would need the
  gate.
- **`a2kbase.html` version bump**: if QA policy forbids layout edits,
  the three `v='20261216-1'` tokens can revert — the content-hashed
  resource URL (`a2k-<sha>.js`) already cache-busts on content
  change; the bump only follows the project's manual-override
  convention.
- **Estimate/reminder wizards keep the legacy two-column
  Company/Name datasheet** by design (additive row-map keys); they
  were NOT converted to the effective-name column.

## PRE-EXISTING TEST FAILURES

None. Final suite **498/498 green**. (Two intermediate failures
during the campaign were both caused by this campaign's in-flight
edits — `CsrfFormTokenTest` on the reduced row map (fixed additive)
and `EngineOnboardingTest.checkReclose` on the removed tax-exempt
select (updated to pin the new inheritance contract) — and neither
exists on the base tree.)

## Commits (branch `worker/wo-newflow`, local only — never pushed)

Base `9b14793`:

1. `427c801` fix(wo): new-WO customer search shows the effective customer name
2. `c33bf46` feat(wo): double-click advances the new-WO flow
3. `b2d6a93` fix(wo): trim the new-WO form; defaults move server-side
4. `6391173` feat(wo): part-number auto-fill on the part-add forms