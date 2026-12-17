# FX-INLINE-PART — queue item fx-wo-inline-part-create

Quick-create parts inline from the WO detail parts pane: type an
unknown part number, create a minimal catalog part (number,
description, price) and add the WO line in ONE step — without leaving
the work order. Branch `worker/fx-wo-inline-part-create`, base
0f27440 (merge of the fx-import-labor-types lane). Local only.

**Result: implemented, RED→GREEN, picker contract untouched.** New
test `WoInlinePartCreateTest` (4 tests): RED first (quick-create
paths failed with no part written / 400), GREEN after. Full suite
under `flock /tmp/errs-tests.lock ./mvnw test`: **813/813** (193 test
classes, 0 failures/errors/skips). Feature commit `e94ce88`.

## Legacy research (provenance first)

- **Legacy affordance**: frmWODetail's Work Order Parts grid row-sources
  its Part # combo (`cboPartID`) from
  `SELECT tblParts.PartID, PartDescription, RetailPrice, HazWaste,
  FET, CoreDep, CoreAveCost, PartTaxable, CoreTaxable, GroupID,
  VedorID, UnitPrice, RetailPriceB/C/D FROM tblParts ORDER BY PartID`
  (corpus `kb/corpus/Autos2000-mde-str16.txt` ~33700); an unknown typed
  number fires the combo's NotInList event, which opens
  **frmAddPartinLIst** (kb/04-mde-analysis.md line 105). Capture:
  `vm/shots/wo-parts-grid-part-dropdown.png` — the open combo lists
  `number + description` rows filtered by the typed prefix
  (G25100-04… → G25100-04xx); no "new" pseudo-row is visible in the
  list itself, creation happens through the NotInList dialog.
- **frmAddPartinLIst fields** (corpus ~77574-77620): txtPartID,
  txtPartDescription, cboGroupID, cboVedorID, txtRetailPrice,
  txtUnitPrice, txtMinQuan, txtReorderQuan, txtOnHand, txtCoreDep,
  txtCoreAveCost, chkPartTaxable, chkCoreTaxable, with validation
  strings "You must enter a part number to continue.", "You must
  first select a Group for this part.", "You must first enter a
  description for this part.", "You must first select a Vendor for
  this part.", "Please enter how many you would like to add."
- **ERRS shape before this lane**: WO detail parts pane
  (`detail.html`) had a Parts Search form posting
  `POST /workorders/{id}/parts` with a `partNumber` datalist type-ahead
  (`partCatalog` ← `WorkOrderViewService.partSearch`); an unresolvable
  number fell back to a non-stock description line and NO catalog part
  was created — the operator had to leave the WO for `/parts/new`.

## CONFIRMED & FIXED

1. **Inline quick-create** — additive, three files:
   - `PartService.quickCreate(number, description, retailPrice)`:
     reuses `create()` (same `validate()`, same duplicate 409), price
     lands on level "A" (retail), no category/min/reorder.
   - `WorkOrderPageController.addPart`: new `quickCreate=true` branch.
     The typed number is RESOLVED FIRST — an existing part never
     duplicates (the select-existing path); only an unresolved number
     creates a minimal part, and the part + WO line commit in ONE
     transaction (nested `inTx` joins — same Spring DataSource).
     Blank number on the quick path → Validation "part number
     required" (legacy: "You must enter a part number to continue.").
   - `detail.html` parts pane: a second "Create part & add" form
     (hidden `quickCreate=true`, required number/description/qty/price,
     reuses the same `partlist` datalist). `parts-window.html` and
     `labor-window.html` untouched (sibling lane owns them).
2. **Picker rank contract untouched** — no SQL changed
   (`partSearchWhere`/`partSearchRank`/`listRank` untouched, arity and
   placeholder order intact); `pickerRankContractIsUnchanged` pins
   exact-before-prefix in the new test.
3. **Regular add regression** — `regularAddKeepsTheNonStockDescriptionFallback`
   pins that the no-quickCreate path still writes a non-stock line and
   creates NO catalog part.

## CONFIRMED, NOT FIXED

1. **Legacy quick-create required Group + Vendor** (validation strings
   above; cboGroupID/cboVedorID in the dialog). The mission limits the
   ERRS minimal part to number/description/price and forbids guessing
   vendor/group, so the ERRS quick form collects neither. Deliberate
   delta — see HANDOFF.
2. **Legacy dialog also carried** min qty, reorder qty, OnHand,
   CoreDep, CoreAveCost and the two taxable checkboxes
   (txtMinQuan…chkCoreTaxable). ERRS quick-create leaves all of those
   at defaults; the full `/parts/new` form remains the place to set
   them.
3. **Combo NotInList minimum-character rule**: observed while probing
   the live VM (labor-grid combo) that NotInList only fires after a
   minimum typed length; the parts-grid threshold was not characterized
   before the VM session ended. ERRS needs no threshold — the
   quick-create form is always visible in the pane.

## SUSPECTED

- None. (The quick-create flow's failure modes are all pinned by
  tests: duplicate-number resolve-first, blank-number Validation,
  non-quick fallback.)

## HANDOFF

1. **Stock-item delta (product decision)**: quick-created parts are
   created **non-stock** (`stock_item = 0`), unlike the catalog default
   (`/parts/new` checks "Stock item" by default). Reason: a brand-new
   part has zero on hand and the minimal form collects no on-hand
   field, so a stock default would make the very first WO line add
   fail the negative-inventory gate (policy REJECT,
   `errs.inventory.negative-policy` default) — the feature would be
   inert. Legacy instead carried `txtOnHand` in frmAddPartinLIst, i.e.
   the operator seeded stock at creation. If product wants stock
   quick-create, the form must grow an on-hand field (or seed an
   opening inventory movement) — out of this lane's minimal field set.
2. **Group + Vendor**: legacy demanded both in the dialog; ERRS
   quick-create has neither (no guessing). Decide whether the quick
   form should grow optional Group/Vendor pickers (the full part form
   and PO Quick Add already have the vocabularies).
3. **Legacy price fields**: frmAddPartinLIst carried BOTH txtRetailPrice
   and txtUnitPrice (plus B/C/D tiers exist in tblParts). ERRS
   quick-create writes the entered price to level "A" only; multi-tier
   pricing stays a full-form concern.
4. **Parts-window (blow-up) parity**: the sibling lane owns
   `parts-window.html` (yellow add-row). If that form should also offer
   inline quick-create, the same `quickCreate=true` contract on
   `POST /workorders/{id}/parts` works unchanged — no new endpoint
   needed.
5. Carried from r8 HANDOFF (not this lane): labor-type dropdown prices,
   totals panel Labor/Parts/Shop/Sublet wording, pcomp/lcomp columns.