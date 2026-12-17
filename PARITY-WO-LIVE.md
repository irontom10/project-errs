# PARITY-WO-LIVE.md — round 8 wave F: WO live-evidence follow-ups

Lane report for `worker/parity-wo-live` (base main 3367594, local
commits only, never pushed). Mission: close the coordinator
live-browser/VM evidence items in
`~/.hermes/cache/errs-r8-live-evidence.md` that the merged WO lane
did not cover — customer-search columns, Check Mileage, the
per-WO print-order tabs, and Jesse's vehicle double-click.

Domain honored: changes confined to `internal/workorder/**` (two
main files) and their tests plus the mandated
`net.errs.portable/H2GridSqlCompatTest` extension. No banking /
inspection / system / reports edits, no shared chrome, no a2k.css
change, no migrations (the wave needed none), no build files.

## Starting reality (what main already carried)

The evidence file predates two merged main commits, so items 1–2
were already implemented when this branch cut:

- `1fecabf` — New-WO customer grid: restore the legacy three columns
  (Name | Company Name | Phone Number) with the round-7 effective
  name kept in Name; `WorkOrderCustomerGridTest` pins the headers,
  both kinds' names, the raw Company cell and the shared row map.
- `ab62caf` + `79258c8` — Check Mileage: the low-odometer
  confirmation two-step, extended to consider open WOs' readings
  (UNION over odometer_in/odometer_out, shop+asset scoped, voids
  excluded); `CheckMileageFlowTest` + `MileagePromptShopScopingTest`.
- `c33bf46` — the new-WO double-click advance (a2k.js
  `errs:rowdblclick` + wizard listeners).
- `2f0cc3a` — per-WO parts/labor print orders (PARITY-WO.md).

This wave's job was therefore: the missing portable coverage, the
VM-scenario and wiring regression pins, and the full real-browser
evidence for all four items — plus honest dispositions.

## Item dispositions

### 1. Customer search result COLUMNS — IMPLEMENTED (verified)

Legacy Find Customer grid: Name | Company Name | Phone Number
(errs-night-vm-city-results-direct.png). ERRS renders the three
columns with the reconciliation the mission asked for: the Name
column keeps the round-7 EFFECTIVE customer name (company for
businesses, first+last for individuals — `OpenTickets.CUSTOMER`),
the Company Name column carries the raw company identity (blank for
person customers), Phone Number the primary contact phone. Company
Name is not deleted; no named-equivalence hand-waving — the legacy
column set is literal.

This wave's contributions:

- `abe99d9` — the production SELECT is now a named hook,
  `WorkOrderViewService.customerSearchSql()`, whose effective-name
  expression binds the shared `OpenTickets.CUSTOMER` constant
  instead of a duplicate inline copy (textually identical — no
  behavior change), and H2GridSqlCompatTest
  `customerSearchSqlExecutesOnH2` executes the real fragment on
  H2 MODE=MySQL: business/person effective names, the raw company
  column, the primary phone, the company LIKE path and the
  vehicle-EXISTS path with CURRENT_DATE — typed binds only.
- Browser proof (checks A1–A5): the fixture business row shows the
  company in BOTH Name and Company cells plus its phone; the person
  row shows "First Last" with a BLANK Company cell; and the live
  City Of Albany row (customer_id 547, shop 363 — present in errs_db_2
  at run time) shows "City Of Albany" in the Company Name column.
  Screenshots `customer-search-three-columns.png`,
  `city-of-albany-columns.png`.

### 2. Check Mileage confirmation — IMPLEMENTED (verified)

Legacy modal: "The odometer reading you entered was 0 and the
previous reading was 118021 would you like to continue." with
Yes/No (errs-night-vm-wo-created-direct.png). ERRS behavior (main):
when the entered odometer is below the asset's previous reading —
the highest non-void reading in the serving shop across BOTH
odometer columns (an open past WO has a reading only in
odometer_in and must still prompt) — the POST interjects the
`mileconfirm` page before the WO is created; Yes re-posts the whole
form (odometer + complaint survive), No returns to the wizard
creating nothing. Zero readings count; the VM's example values are
nowhere hard-coded.

This wave's contributions:

- `052aa23` — `CheckMileageFlowTest.zeroEnteredAgainstPositive
  ReadingPrompts`: the VM's exact zero-entered case with PLANTED
  readings (0 vs 700): the message carries both planted values, No
  creates nothing, Yes creates the WO with the zero odometer intact.
  Regression pin (green against base by design — the behavior
  shipped in main; the test guards it against drift).
- `abe99d9` — the prompt SQL is now the named hook
  `WorkOrderPageController.previousMileageSql()`, and H2GridSqlCompatTest
  `checkMileagePreviousReadingSqlExecutesOnH2` executes it on
  H2 MODE=MySQL: UNION across in/out columns, shop scoping, void
  exclusion and the reading-less NULL state — typed binds only.
- Browser proof (checks C1–C5): entered 0 against the planted 700
  reading fires the prompt carrying the planted values, Yes and No
  buttons render, No returns to the wizard (customerId preserved,
  nothing created — the WO re-fires on the retry and Yes creates
  WO 2), and the database end state proves it:
  `R8F…-P asset=B odo_in=700` (planted), `19471 asset=A odo_in=900`
  (double-click create), `19472 asset=B odo_in=0` (Yes path) —
  exactly three WOs, so No created nothing. Screenshot
  `mileage-prompt.png`.

### 3. Parts Print Order + Labor Print Order — EQUIVALENT-with-evidence

The legacy per-WO tabs (errs-night-vm-wo-created-direct.png:
Work Order Parts | Parts Search | Parts Print Order | Work Order
Labor | Labor Search | Labor Print Order) exist in ERRS since
`2f0cc3a` as the WO detail's tab bar: "Parts Print Order" and
"Labor Print Order" tab buttons switch to panes listing the WO's
lines in `line_number` order, each pane carrying a "Print Order"
toolbtn that opens the errs-paper print document
(`/workorders/{id}/print-order?kind=parts|labor`, captions "WORK
ORDER PARTS PRINT ORDER" / "WORK ORDER LABOR PRINT ORDER"). The
Parts dropdown also links the parts print order directly.

Honest delta (documented on the page since 2f0cc3a): the legacy
POrder column has no ERRS counterpart — the work order line_number
IS the per-WO print order.

Verification this wave (no code gap found): browser checks D1–D6 —
both tab buttons, both panes visible after the tab click, both
panes listing a planted part/labor line, and both print pages
rendering their own kind's line and not the other's — plus
`WorkOrderPrintOrderTest` (3, green). Screenshots
`wo-detail-parts-print-tab.png`, `wo-detail-labor-print-tab.png`,
`print-order-parts.png`, `print-order-labor.png`.

### 4. Vehicle double-click advance — IMPLEMENTED (verified)

Jesse's explicit requirement (live evidence: City Of Albany ->
18044 double-click flow works end to end). ERRS carries it since
`c33bf46`: a2k.js emits `errs:rowdblclick` on shared grid rows
(#errs-list keeps its prior behavior) and the wizard listens —
customer row drives Continue (advance to the vehicle list), vehicle
row submits the WO form (create). Continue remains the
single-click fallback.

This wave's contributions:

- `6ab99f8` — `WorkOrderDoubleClickWiringTest` (3 tests) pins both
  wiring layers at suite speed: the wizard's listeners
  (requestSubmit / go.click / Continue fallback), the
  double-clickable asset rows + hidden assetId input on the
  selected customer page, and a2k.js's dispatcher.
- Browser proof (checks B1–B4): a REAL CDP-style double-click on
  the customer row advanced to the vehicle list (URL gained
  customerId), both fixture vehicles rendered, and a real
  double-click on a vehicle row (with odometer 900 entered)
  created WO 19471 and landed on its detail. Screenshot
  `double-click-wo-created.png`.

## Wave commits

- `abe99d9` test(portable): H2 compat for the customer-search and
  Check Mileage SQL (+2 tests; red first — compile failure against
  base, the hooks absent — green after; the six touched classes
  17/17 before commit).
- `052aa23` test(wo): pin the Check Mileage zero-entered VM
  scenario (+1 test; pin — green against base by design).
- `6ab99f8` test(wo): pin the new-WO double-click wiring
  (+3 tests; pin — green against base by design).
- final docs commit: this report + the locked-suite log.

Red-green discipline note: the three code/test commits carry the
two genuinely new test surfaces (the H2 hooks, red via compile
failure) and three regression pins for behavior already in main —
pins cannot go red without a regression, which is their point; the
real-browser probe is the behavioral red-green for items 1–4.

## Test totals

- Baseline (main 3367594): 707/707.
- This wave: +6 — H2GridSqlCompatTest +2 (now 8),
  CheckMileageFlowTest +1 (now 3), WorkOrderDoubleClickWiringTest
  +3 (new).
- Full locked suite: `flock -w 7200 /tmp/errs-tests.lock ./mvnw test`
  — **713/713 green, BUILD SUCCESS, exit 0**
  (`logs-fullsuite-r8wo-live.log`, `set -o pipefail`, full output
  in the file; 0 failures, 0 errors, 0 skipped).

## Browser-check inventory

Playwright 1.59.x driving system Chromium headless against a
private dev instance on port 8100 (dev profile, loopback,
errs_db_2 shop 363; `ss -ltn` checked before launch — 8090/8091
main, 8092-8099 prior lanes, 8101/8102 siblings all untouched).
Probe `~/.hermes/cache/scratch/opencode/errs-browser-r8wo-live.mjs`,
wrapper `errs-r8wo-live.sh` (seed -> probe -> end-state verify ->
trap cleanup -> residue proof).

**22/22 checks PASS, zero JS console errors, zero failing HTTP
responses** (results: `r8wo-live-results.json`):

- A (customer columns, 5): three-column headers; business effective
  name + Company cell + phone; person effective name + blank
  Company; City Of Albany 547 Company cell.
- B (double-click, 4): customer dblclick -> vehicle list; fixture
  vehicles render; vehicle dblclick -> WO created + detail renders.
- C (Check Mileage, 5): prompt fires with planted values; Yes/No
  present; No -> wizard, nothing created; prompt re-fires; Yes ->
  WO created.
- D (print orders, 6): both tab panes visible + listing the planted
  lines; both print pages render their own kind only.
- E (hygiene, 2): zero console errors; no >=400 responses.

Screenshots (8) under
`~/.hermes/cache/scratch/opencode/r8wo-live-shots/`:
customer-search-three-columns.png, city-of-albany-columns.png,
double-click-wo-created.png, mileage-prompt.png,
wo-detail-parts-print-tab.png, wo-detail-labor-print-tab.png,
print-order-parts.png, print-order-labor.png.

The probe's first run caught one probe-side defect (the pane
inspection matched the tab button instead of the pane div —
`[data-pane=…]` is shared by button and pane); fixed with
`div[data-pane=…]` scoping and re-run clean. No app defect.

## Cleanup proof (zero residue)

Fixture wrapper cleanup (trap) removed every planted row —
business + person customers, their contact, both assets, both
links, the planted past WO and the two probe WOs with their
parts/labor lines. Residue proof (wrapper output, all must be 0):

    customers=0 contacts=0 assets=0 links=0 wos=0
    partlines=0 laborlines=0

The port-8100 instance is stopped (`ss -ltn` shows nothing on
8100). Tree state: the only working-file addition was the
locked-suite log (committed with this report); no ambient dev-data
assertions anywhere (every test plants + self-cleans; every probe
fixture is marker-tagged and trap-removed).

## Unresolved live questions (coordinator/owner)

1. **Legacy No path detail** — the VM evidence captures only the
   Yes path ("Actions Yes / No"). ERRS's No returns to the wizard
   with customerId preserved but drops the entered odometer and
   complaint. If the legacy No preserves the form values, that is a
   small follow-up (carry the values back on the No link).
2. **Legacy odometer default 0 vs ERRS blank** — the VM Select
   Vehicle grid shows "Odometer defaults to 0"; the ERRS wizard
   input starts blank, and a blank submission creates the WO with
   no reading and no prompt. If the owner wants legacy
   default-0 semantics (blank = 0, so it prompts against any
   positive previous reading), it is a one-attribute wizard change —
   owner call, not taken on evidence alone.
