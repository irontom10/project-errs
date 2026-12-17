# PARITY-WO-FOLLOWUPS.md — round 8: work-order/accounting follow-up lane

Scope: the five concrete round-8 handoffs — WO part-picker alias
lookup, the legacy three-column new-WO customer grid, Check Mileage
confirmation, maintained shop-scoped payment terms, and the shared
hidden-dialog click-interception guard. Domain ownership honored:
`internal/workorder/**`, the accounting payment-type-specific files,
`a2k.css` for the hidden guard ONLY (the single user-authorized
exception), associated templates/tests, and `shop_preferences`
read/write for the terms list. No migrations, no schema changes;
print/system/interchange/inventory/banking lanes untouched; engine
money semantics untouched. Check Mileage needed NO schema — the
previous reading simply lives in two existing columns (below).

Sources read before editing: `~/.hermes/cache/errs-r8-live-evidence.md`,
`PARITY-PARTS.md` HANDOFF, `PARITY-ACCOUNTING.md` HANDOFF,
`CONVENTIONS.md`, kb/03-db-schema-raw.sql (tblTypeofPayment),
kb/06 (aliases), kb/13-history-import.md, kb/15-parity-matrix.md.

Verification: red-green per item (new tests run against base code
before the fix), per-item targeted suites, the full locked suite
under `flock -w 7200 /tmp/errs-tests.lock ./mvnw test` (BUILD
SUCCESS, exit 0), and real-browser automation (Playwright/Chromium
headless, probe `/tmp/opencode/probe-r8wo-followups.js`) against a
private dev instance on port 8092 (dev profile, loopback, shop 363,
dev DB `errs_db_2`). Browser fixtures (R8WOPROOF customers/asset,
R8ALIAS1 alias, R8PT-BROWSER term) seeded via SQL and self-cleaned;
cleanup proof below. **17/17 browser checks passed, zero console
errors**; screenshots in
`/home/irontom10/.hermes/cache/scratch/opencode/r8wo-followups-shots/`
(`r8wo-1-three-column-grid.png` … `r8wo-6-quick-add-dialog.png`),
results JSON `/tmp/opencode/r8wo-followups-results.json`.

## IMPLEMENTED (per-item, hashes + evidence)

### 1. WO alias lookup — commit `5475a26`

`WorkOrderViewService.partSearch` now resolves `part_number`,
`description` AND symmetric `part_aliases.alternate_number` with the
proven `PartService.listWhere`/`listRank` pattern: `EXISTS` on aliases
(one row per part even with several matching aliases — no duplicates),
exact > prefix > contains ranking, LIKE escaping, cap clamped 1..500.
New `GET /api/v1/workorders/part-search`; `wo-part-autofill.js`
refreshes the part datalist live via `suggest()` so typing an alias
offers the part's own number before submit.

- Tests: `WorkOrderPartAliasSearchTest` (dev MySQL) +
  `WorkOrderPartSearchCompatTest` (portable H2 MODE=MySQL), both
  red on base, green after.
- Browser: typing `R8ALIAS1` (alias of part `0001` SMOKE PUFF
  LIMITER) replaced the datalist with exactly `0001|SMOKE
  PUFF LIMITER`; selecting it added the stock part line
  (`work_order_parts` row verified). Screenshot
  `r8wo-3-alias-suggestion.png`. Note: part `0001` carries no vendor
  cost and level A has no fixed price, so the existing pricing
  validations honestly require an actual cost/manual price — the
  probe enters them (2.50 / 9.99); no semantics changed.

### 2. Three-column new-WO customer grid — commit `1fecabf`

`new.html` restores the legacy datasheet columns **Name | Company
Name | Phone Number** (errs-r8-live-evidence.md:20,29). The Name
column keeps the round-7 EFFECTIVE name (company for businesses,
first+last for individuals); Company Name carries the raw company
identity (blank for person customers); the `customerSearch` row map
(name/company/first/last/phone) is unchanged, so the estimate and
reminder wizard contracts hold.

- Tests: `WorkOrderCustomerGridTest` (dev profile, MockMvc,
  fixture-tagged, self-cleaning) red→green — three headers in legacy
  order, both kinds' effective names, business company cell, blank
  person company, shared row-map keys. The round-7
  `WorkOrderGridEffectiveNameTest` still passes.
- Browser: `q=R8WOPROOF` returned the business row
  `[R8WOPROOF BIZ, R8WOPROOF BIZ, 555-0180]` and the person row
  `[R8WOPROOF PERS, "", ""]`. Screenshot
  `r8wo-1-three-column-grid.png`.

### 3. Check Mileage — commit `79258c8`

The first implementation (WorkOrderPageController.create) compared
only `MAX(odometer_out)` — but legacy tblWorkorders carries ONE
VehicleMilage column written at WO creation, and ERRS splits the
reading into `odometer_in` (creation; `createWo` persists it,
WorkOrderService.java:100-147) and `odometer_out` (completion). A past
WO that never completed carries its reading only in `odometer_in`
(14 such WOs in dev shop 363), so the prompt was silently skipped.
kb/15-parity-matrix.md:366 confirms the prompt persists
`odometer_in`. Fix: UNION both columns (MAX over the union), keep
shop+asset scoping, count zero readings ("including 0"), exclude
soft-deleted (void) WOs (legacy hard-deletes those). No schema
change was needed.

- Yes re-posts the whole hidden form, so odometer AND complaint
  survive; No returns to the wizard creating nothing; Jesse's vehicle
  double-click flow is untouched (the confirmation may interject;
  Continue is never required after Yes — the probe drives BOTH the
  customer and vehicle rows via real double-clicks).
- Tests: `CheckMileageFlowTest` (dev profile, MockMvc,
  self-cleaning) red→green — open-WO reading prompts with the planted
  values 100/500 (never the VM's 0/118021 example), No creates
  nothing, Yes preserves odometer+complaint, zero readings count,
  void WOs and missing readings skip the prompt.
  `MileagePromptShopScopingTest` still passes.
- Browser: prompt rendered "The odometer reading you entered was 100
  and the previous reading was 500 would you like to continue.";
  Yes created the WO (`work_orders` 1→2, row `100 / R8WO complaint
  proof`); No returned to the wizard with the count unchanged at 2.
  Screenshots `r8wo-2-check-mileage-prompt.png`.

### 4. Maintained payment terms — commit `c87ec90`

`WorkOrderViewService.terms()` no longer derives its list solely from
`DISTINCT invoices.payment_terms`. New accounting-lane
`PaymentTypesService` + `PaymentTypesController` +
`payment-types.html` maintain a shop-scoped list in `shop_preferences`
(key `paymentTermsList`, `|`-delimited; codes ≤ 50 chars per legacy
tblTypeofPayment.PaymentTermsID Text(50); ≤ 100 terms; duplicate /
blank / `|`-containing codes rejected 400). The page offers add,
rename-in-place, delete (with per-code invoice-usage counts and the
default-code marker); the legacy frmPaymentTypes is an ORPHAN with no
mapped menu path (kb/15-parity-matrix.md:317), so maintenance hangs
off a "Terms…" link at the WO detail select — the point of use.

- `terms()` serves the maintained list and falls back to the
  invoice-derived terms while it is empty (existing shops keep their
  current select); the `{code}` row contract and the complete()/
  reclose() `"13"`→AR gate are unchanged; rename/delete never rewrite
  invoice history.
- Tests: `PaymentTypesTest` (dev profile, MockMvc, owns the pref key
  and removes it in cleanup) — red on base (service absent), green
  after: fallback baseline, add/order/validation, rename,
  delete-safety, empty-list fallback, usage map.
  `WorkOrderPaymentGuardTest` + `WorkOrderPartSearchCompatTest` still
  pass.
- Browser: added `R8PT-BROWSER` via the page, the WO detail terms
  select offered it, delete via the page removed it. Screenshots
  `r8wo-4-payment-types-page.png`, `r8wo-5-wo-detail-terms.png`.

### 5. Shared hidden-dialog guard — commit `7952987`

The shared `.a2k-dialog-backdrop` rule sets `display:flex`, which
outranks the UA `[hidden]` rule (author styles beat UA styles), so a
"closed" backdrop carrying the `hidden` attribute still rendered and
intercepted every click (real-browser finding on the purchasing PO
datasheet; the parts lane had to scope a local `#qa-part[hidden]`
workaround). Systematic guard in `a2k.css`:
`.a2k-dialog-backdrop[hidden] { display: none; }` — the
attribute-qualified selector (specificity 0,2,0) beats the class rule
(0,1,0), so the handoff's "or equivalent" needs no `!important`.

- Tests: `src/test/browser/hidden-dialog-guard.test.mjs`
  (`node --test`) pins the guard — red before, green after.
- Browser: the CSSOM rule is served (`display=none`); the hidden
  backdrop does NOT intercept (`elementFromPoint` at viewport center
  misses it); Quick Add still raises for an unknown part number
  (vendor + quantity gates satisfied first — the PO form's existing
  required-vendor/quantity validation runs before the QA prompt);
  Cancel restores click-through. Screenshots
  `r8wo-6-quick-add-dialog.png`. The purchasing local workaround
  stays (same effect, harmless; purchasing lane's file).

## UNRESOLVED / HANDOFF

- **Legacy tblTypeofPayment fields** (kb/03-db-schema-raw.sql:1054):
  `TypeofPayment` (display name), `DiscountPercent`, `DiscountDays`,
  `Days`, `UseWithAR` have NO ERRS consumer (grep: only a
  WorkOrderService comment on the UseWithAR gate semantics already
  handled by the AP/AR marker pair) and NO corpus form definition
  (frmPaymentTypes/frmPaymentTypeSub appear as form names only —
  Autos2000-mde-str16.txt:621,623,26251,35295,58865,74969). Not
  invented; the maintained list carries the terms NAMES only, which
  matches kb/13-history-import.md:116,173 (invoices carry the
  tblTypeofPayment name). A future lane with VM form evidence can
  extend `paymentTermsList` or migrate properly.
- **`workorder-wizard.test.mjs`** (node harness): fails 2/3 at base
  `db1fb69` — the fake `document` lacks `addEventListener` for the
  round-7 `errs:rowdblclick` listener (confirmed via stash test on
  the base). Pre-existing harness gap, not a regression from this
  lane; the harness stub needs the listener before that file is
  usable as a gate.
- **`part_aliases` is empty in the dev DB** (18,747 parts, 0 alias
  rows): the alias browser proof seeded `R8ALIAS1` and removed it.
  Historical imports carry no aliases — alias search only pays off
  once shops maintain alias rows.
- **purchasing/form.html** local `#qa-part[hidden], #qa-vendor[hidden]`
  workaround is now redundant (the shared guard covers it) but was
  left in place — purchasing lane's file.

## Test totals

- This lane added 7 Java test methods (WorkOrderPartAliasSearchTest
  1, WorkOrderPartSearchCompatTest 1, WorkOrderCustomerGridTest 1,
  CheckMileageFlowTest 2, PaymentTypesTest 2) plus the node guard
  test (outside the maven suite).
- Full locked suite at HEAD `7952987`: **570/570 green**
  (`flock -w 7200 /tmp/errs-tests.lock ./mvnw test`, BUILD SUCCESS,
  exit 0; log `/tmp/opencode/full-suite-r8wo.log`). 570 − 7 = 563,
  the base-derived baseline — no regression, no unexplained delta.
- Red-green per item: every new test ran against base code first
  (item 4 additionally proved red by removing the service).
- Browser battery: **17/17** incl. the console-error check (clean
  across every flow); probe `/tmp/opencode/probe-r8wo-followups.js`.

## Cleanup proof

Fixtures deleted after verification in dependency order (WO part
lines, WOs, asset links, asset, customer contacts, customers, alias,
pref key). **Post-sweep counts: customers 0, assets 0, work_orders 0,
part_aliases 0, shop_preferences paymentTermsList 0.** The private
dev instance on 8092 was stopped (listener PID killed; port verified
closed; no worktree JVM remains). The 8090/8091 listeners on the box
are pre-existing instances of the MAIN repo (`~/git/project-errs`),
untouched by this lane. Screenshots/results retained outside the repo.

## PRE-EXISTING TEST FAILURES

None in the maven suite (570/570 green). The node harness gap
(`workorder-wizard.test.mjs`, 2/3 at base) is documented under
UNRESOLVED/HANDOFF — confirmed pre-existing by stash test on
`db1fb69`, unaffected by this lane.

## Commits (branch `worker/parity-wo-followups`, local only — never pushed)

Base `db1fb69`:

1. `5475a26` WO part picker: resolve alias numbers with exact-match precedence
2. `1fecabf` New-WO customer grid: restore the legacy three columns
3. `79258c8` Check Mileage: previous reading considers open WOs too
4. `c87ec90` Payment terms: shop-maintained list with invoice fallback
5. `7952987` a2k.css: hidden attribute closes dialog backdrops
