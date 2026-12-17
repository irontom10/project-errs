# PARITY-PARTS.md — Jesse round 8: parts/purchasing/canned/vendor parity lane

Scope: the assigned round-8 parity gaps — alias-based part search,
Quick Add creation, cost/group/label workflows, the printable order
form, tire/ADXP/MightyParts triage, canned confirm/blow-ups, and the
three FK defects carried by FIXES-FK. Domain ownership honored:
changes confined to `internal/parts/**`, `internal/purchasing/**`,
`internal/canned/**`, `internal/vendor/**`, their templates/static/
scripts/tests, plus the parts-specific report implementations
(frmSelectLabel label sheet + frmPLGroups criteria in
`internal/reports`). No engine pricing/inventory internals; no
catalog price prefills; no direct stock adjustments; no invented
external catalog data; no shared chrome/CSS/fragments; no build
files; no migrations; WorkOrderViewService untouched (HANDOFF note).

Verification: red-green per increment (stash-to-old-code proof for
every new test), the owned-module suites, the full locked suite under
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test`, and real browser
automation (`live-parts-ui.test.mjs`, Playwright/Chromium headless)
against a private dev instance on port 8094 (dev profile: permitAll,
CSRF off, loopback-only; dev DB `errs_db_2` shop 363). Browser
fixtures are BR16-tagged and self-cleaning; cleanup proof below.

## IMPLEMENTED (per-form status, hashes + browser evidence)

### 1. Alias-based part search (kb/06) — commit `12c10ee`

`PartService.list`/`searchPage` resolve a generic `q` against ANY
`part_aliases` entry (symmetric cross-reference: OEM/manufacturer/
SKU numbers all resolve), ranked exact > prefix > contains, with LIKE
metacharacters escaped; the constructs work on both MySQL and the
portable H2 (MODE=MySQL). One row per part for the exact hit is
structural (`uq_part_alias (part_id, alternate_number)`).

- Red-green: `PartAliasSearchTest` (red pre-fix: "alias
  alternate_number must match" false; green post).
- Browser: `/parts?q=ALQALT-BR16` lists `ALQ-BR16` via the alias
  (live-parts-ui check 1).

### 2. Quick Add creation on the PO datasheet (kb/07) — commits `1d2cddc` + `1faaed7`

Legacy frmQAParts / frmQAPartsDetail / frmQAVendor /
frmQAVendorDetail prompts ("This Part Could Not Be Found" corpus
27043, "This Vendor Could Not Be Found" 27219, "would you like to
add it?" 78165): unknown typed part/vendor numbers on the PO
datasheet raise the inline a2k QA prompts: **&Quick Add** POSTs
`/api/v1/parts` (409 duplicate accepted — PO create resolves by
number anyway) and re-submits the form via `form.requestSubmit()`
(return-to-origin, row intact); **&Setup** opens
`/parts/new?number=<typed>` in a new tab (prefill via the
`prefillNumber` model attribute); the vendor QA posts the existing
`/vendors` form endpoint and appends/selects the new option from the
redirect URL. The legacy alternate-number prompt (79225, "would you
like to search the Alternate part number") is the kb/06 resolution
rule now implemented in the search itself (section 1).

- Red-green: `PartsQuickAddTest`; `po-entry.test.mjs` stub-DOM
  harness 5/5 (3 red pre-fix).
- Browser: 8 checks — vendor QA creates+selects `VQA-BR16`, part QA
  raises on `QAP-BR16` with the typed number and the `&Setup` prefill
  href, Quick Add re-submits to the PO detail, the part exists in the
  catalog afterwards.
- **Real-browser finding fixed**: the shared `.a2k-dialog-backdrop`
  rule (`display:flex`) outranks the UA `[hidden]` rule, so the
  closed QA dialogs intercepted every click — a scoped
  `#qa-part[hidden], #qa-vendor[hidden] { display:none }` in
  `purchasing/form.html` (shared CSS untouched; HANDOFF note).

### 3. Tire search — frmOnHand "Limit to Tires" + frmTireQE/frmTireSearchWO — commit `6c8952a`

Legacy `frmOnHand` `cboTires` ("Limit to Tires" No/Yes) +
`txtTireSize` LIKE queries (corpus 75871/75873) and the frmTireQE /
frmTireSearchWO TireSize surfaces: the parts search gains a
`tires=on` restriction over the `is_tire` column ERRS already
carries (14 imported tire parts), combinable with the existing
tire-size filter; the Parts menu gains a Tire Search entry
(`/parts?tires=on`).

- Red-green: `PartTireSearchTest` (red pre-fix: "non-tire part is
  excluded" false; green post).
- Browser: 4 checks — nav entry exists, tire fixture listed,
  non-tire fixture excluded, checkbox checked.
- kb/15 rows 377-378 delta ("no tire-search UI") resolved. The
  dealer-variant saved queries themselves (Tire Depot:
  `~sq_dFloridaQE~sq_dTire Depot Parts`) have no tables in the shop
  MDB — corpus-only, recorded under triage.

### 4. Canned blow-ups + conformation — commit `a09c70c`

Legacy `frmCannedPartsBlowUp` / `frmCannedLaborBlowUp`:
kind-specific windows over the consolidated grid
(`/canned/{id}/parts`, `/canned/{id}/labor` — `CannedJobsService.
blowUp` filters lines and computes the frmCannedTotals subtotal over
the filtered set; toolbar links on the detail page). Legacy
`frmCannedConfirm` ("Canned Job Conformation" — corpus: "Canned Job
was imported successfully" + "The following field matched..." +
Vehicle labels): copy-to-WO now returns to the canned job with
`?imported=<woId>` and renders the conformation dialog with the
job's matched vehicle fields (manufacturer/model/year range) and an
Open Work Order link.

- Red-green: `CannedBlowUpTest` (red pre-fix: 404; green post);
  9/9 canned tests.
- Browser: 5 checks — parts blow-up shows part lines only, labor
  blow-up the inverse, a REAL copy-to-WO (WO 20759) lands on the
  conformation dialog with the matched vehicle fields.

### 5. frmSelectLabel label sheet + frmPLGroups/frmPLGroupsAll criteria — commit `421a395`

Legacy `frmSelectLabel` (pCols/pStart label-sheet selection; kb/13
records it render-only — this gives it the underlying data surface):
`/reports/print/parts-barcode` renders a real label grid (pCols
labels per row, pStart numbering, digit-only parsing in
`ReportPageController`) when the criteria are given, flat table
otherwise; the view page exposes the selection criteria. Legacy
`frmPLGroups` / `frmPLGroupsAll` (cboPartGroup/cboLaborGroup +
finished-date range; corpus 50683+): scope
(PartsSub/LaborSub/All — the consolidated-variant selector) + group
code/name criteria on the pl-groups view; the range is the generic
From/To fields. "Across" carries no resolvable definition in the
compiled corpus and is folded into pCols.

- Red-green: `ReportLabelSheetTest` (red pre-fix: no "Part # from"
  criteria; green post).
- Browser: 2 checks — label sheet grid note + fixture part with
  pCols=2/pStart=5.

### 6. Printable order form — kb/15 delta resolved (no new code)

kb/15 row 278 delta: "ERRS purchasing POs cover order data but have
no print surface". The delta is stale: the print surface landed with
the PO Creation window parity (`d653bbc` — maroon toolbar "Print
Purchase Order" → `/reports/print/order-form(po=<id>)`), and the
`rptOrderForm` family is verified in 12-report-matrix (HTML+JSON
live audit 212/214, CSV+PDF E2E, print layout parity kb/13). The
legacy form window's own fields (YourName/CompanyName/ShipTo/
BillTo/Phone/Fax/Email/Notes + the 1000/1000A module checkboxes) are
Jazz Designs software-order metadata — `tblOrderForm` is absent from
the shop MDB (kb/15) — so the PO print surface is the shop-side
counterpart.

- Browser: 2 checks — the PO detail offers the print link and the
  print view renders the PO (vendor + line) end to end.

### 7. FK defects trio (FIXES-FK HANDOFF) — commit `df4207c`

`CannedJobsService.addLine` (part_id / labor_code_id),
`PurchasingService.normalizeLine` (raw partId) and
`PartService.create/update` (category_id) carried dangling refs into
FK violations surfaced as Invariant 500; each now validates at the
edge (Validation 400) before insert. PartService also gains the QA
F4 width contract (part_number 100, description 500). Adjacent write
paths audited clean (addAlias/addVendorPart/addKitComponent/
writePrices/vendor requireExists).

- Red-green: `PurchasingFkTest`, `CannedJobsFkTest`,
  `PartCategoryFkTest` — red confirmed pre-fix via stash
  (Invariant 500s), green post; 24/24 owned-module tests at the time.

## BLOCKED

### frmMightyPartsSearch — external jobber-catalog transport unavailable

The only legitimate BLOCKED candidate (mission rule: only unavailable
third-party catalog transport may be BLOCKED). Corpus evidence:
NameMap-only entries (lines 427, 35358, 58803, 74801, 79165, 80712),
the saved-query trace `~sq_cfrmMightyPartsSearch~sq_ccboPartGroup`
(2657), and `qryMightyPartsPrices` filtering PartNumber /
cboPartGroup / txtDesc / txtAAIACode against the external temp tables
`tblTempMightParts` / `tblTempMightPartsPricing` /
`tblTempMightParts333` (83340, 83354-83356) in the Mitchell-interface
context. No form definition in the compiled corpus, no jobber table
in the shop MDB, and no transport to refresh external prices. The
parts list toolbar renders the honest disabled "Search Mighty
Catalog" button (kb/13 inert-tooltip convention); `/parts` search
covers local selection. kb/15 line 252.

## TRIAGE (unresolvable from corpus — recorded, not blocked)

- **frmADXP family + frmADOption (7 forms)** — ORPHAN: no mapped menu
  path, no `tblADXP*` table in the shop MDB, MDE compiled — behavior
  unresolvable. Corpus traces only: NameMap entries (lines 54-66),
  `~sq_cfrmADXP` (1407), `~sq_cfrmADXPMatches~sq_clstMatch2` /
  `~sq_clstmatch` (1408, 1411). kb/15 lines 27-33.
- **frmCostPart** — NameMap-only (209, 35482, 58680, 74453, 78334,
  80597) + `~sq_cfrmCostPart~sq_ccboGroup` (1725); no form definition
  in the corpus. The parts cost fields exist in the ERRS parts module
  (unit cost column; price updates verified via frmPartsUpdateABCD).
  kb/15 line 125.
- **frmTireQE / frmTireSearchWO dealer variants** — the Tire Depot
  saved queries (`~sq_dFloridaQE~sq_dTire Depot Parts`) have no
  tables in the shop MDB; the local-catalog tire-search delta they
  carried is resolved (section 3). kb/15 lines 377-378.

## HANDOFF

- **WorkOrderViewService.partSearch alias integration (one line)** —
  the WO-side part picker (line ~940) matches only
  `part_number LIKE ? OR description LIKE ?`; add
  `OR EXISTS (SELECT 1 FROM part_aliases al WHERE al.part_id =
  parts.part_id AND al.alternate_number LIKE ?)` with the same `q`
  argument to close the kb/06 symmetric-resolution gap there
  (FIXES-WONEW SUSPECTED, parts round). Forbidden to edit in this
  lane; `PartService.list` is the in-domain proof of the pattern.
- **`.a2k-dialog-backdrop` hidden-attribute gap** — the shared rule's
  `display:flex` beats the UA `[hidden]` rule; any future
  hidden-attribute dialog in any module hits the same click
  interception. This lane scoped the fix locally
  (`purchasing/form.html`); a shared `[hidden] { display:none }`
  guard in `a2k.css` would be the systematic fix (shared-CSS lane).
- **Report touchpoints** — the frmSelectLabel/frmPLGroups criteria
  live in `internal/reports` (ReportCriteria, ReportPageController,
  print.html); owned here as "report implementations specific to
  these modules". Flag if lane policy disagrees — the parts-barcode
  label feed and pl-groups report are parts/inventory surfaces.

## Test totals

- Owned-module suites (parts + purchasing + canned + vendor +
  reports): **44/44 green** at `421a395` (8 parts, 3 purchasing,
  5 canned, 1 vendor, 6 report classes; the lane added
  PartAliasSearchTest, PartsQuickAddTest, PartTireSearchTest,
  CannedBlowUpTest, PurchasingFkTest, CannedJobsFkTest,
  PartCategoryFkTest, ReportLabelSheetTest).
- Full locked suite: **506/506 green** (`flock -w 7200
  /tmp/errs-tests.lock ./mvnw test`, BUILD SUCCESS, exit 0; log:
  `/tmp/opencode/errs-full-suite-r8.log`). The lane added 8 test
  methods (one per new test class); 506 − 8 = 498, the FIXES-WONEW
  baseline — no regression, no unexplained delta.
- Browser battery: `live-parts-ui.test.mjs` **22/22** incl. the
  console-error check (clean across every flow); `po-entry.test.mjs`
  VM harness **5/5**.

## Cleanup proof

BR16 fixtures deleted after verification in dependency order
(canned job lines/job 269, labor code CBL-BR16, the ALQ alias, parts
ALQ/TIREB/LBQB/QAP-BR16, vendors VQA-BR16, the QA-created POs and
their lines, and the copy-to-WO rows on WO 20759). **Marker sweep:
0 rows across all ten lane markers** (parts/aliases/labor/canned/
canned-lines/vendors/POs/PO-lines/WO-parts/WO-labor LIKE '%BR16%'
plus the Quick Add fixture description). Absolute table counts had
drifted from the reconnaissance baseline (parts 16336, vendors 3322,
canned_jobs 270, labor_codes 523) because other lanes were active on
the shared dev DB during the campaign — none of the drift is
attributable to this lane (every lane marker is zero). The private
dev instance on 8094 was stopped (keepalive loop + JVM killed by PID;
port verified closed) before this report.

## PRE-EXISTING TEST FAILURES

None. Final locked suite **506/506 green** (BUILD SUCCESS, exit 0);
the 498/498 FIXES-WONEW baseline plus the lane's 8 new test methods
account for the total exactly.

## Commits (branch `worker/parity-parts-catalog`, local only — never pushed)

Base `b8303c1`:

1. `df4207c` fix(fk): validate part/labor/category refs at the service edge
2. `12c10ee` feat(parts): symmetric alias resolution in catalog search (kb/06)
3. `1d2cddc` feat(purchasing): Quick Add on the PO datasheet (kb/07)
4. `6c8952a` feat(parts): tire search — Limit to Tires (frmOnHand cboTires)
5. `a09c70c` feat(canned): parts/labor blow-ups and conformation dialog
6. `421a395` feat(parts): frmSelectLabel label sheet + frmPLGroups criteria
7. `1faaed7` test(browser): real-browser verification of the round-8 UI workflows
