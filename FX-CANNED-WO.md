# FX-CANNED-WO.md — fx-wo-canned-job-workflow

Lane: WO-detail integration of the canned module (Jesse: "canned jobs
should be done like this"). Branch `worker/fx-wo-canned-job-workflow`,
worktree `/tmp/opencode/wt-fx-wo-canned-job-workflow`. Commits:
84d0163 (feature), 65db208 (test battery), this report last.

## Surfaces probed

- **Legacy research copy** (`~/git/autos2000`):
  - Captures `vm/shots/wo-detail-legacy-full.png` (frmWODetail:
    toolbar Print Veh Hist / Edit Work Order / **Use Canned Job** /
    Internal Comments / Payment / Print Estimate / Exit; the
    **Canned Job Quick Code:** field under Vehicle Problems; Order
    Parts "SERVICE CALL EAST ALBAN" $55.00 + Order Labor "INSP. UNIT
    FOR OIL LEAK" $155.00 1.00hr) and
    `vm/shots/select-canned-job-legacy.png` (Select Canned Job dialog:
    toolbar Add a Canned Job / Canned Job Detail / Accept Canned Job /
    Exit; Search For field; green "Please select a Canned Job" header;
    yellow grid of code/description/equipment/price rows).
  - Corpus `kb/corpus/Autos2000-mde-str16.txt`: 32615 (frmWODetail
    `txtCannedQC` + "Canned Job Quick Code:" label), 83226 (row
    sources keyed on `tblCanedParts.CanedID` /
    `tblCanedLabor.CanedID` = `frmWODetail.txtCannedQC` — the quick
    code carries the CanedID), 10732-10790 (frmCannedSelect:
    `lstCanned` ← `qryCannedListSelect`, `txtCannedID =
    [lstCanned].Column(0)`, `txtWOID = frmWODetail.WorkOrderID`,
    cmdSave "Accept Canned Job", cmdAdd, cmdCannedDetail, cmdClose
    Exit, `txtFind` "Search For"; listbox widths
    `0;2880;2160;1080;1080;1080;1080` = hidden CanedID + 6 visible
    columns), 39730 (`qryCannedList`: header fields + Parts/Labor/Total
    from `qryCannedTotals`, ORDER BY Name), 81719 (frmCannedSelect
    `txtFind` = `Desc LIKE *q*`; frmCannedSelectQE = Name LIKE q*;
    frmCannedSearch = desc/name/make/model).
  - Schema `kb/03-db-schema-raw.sql`: tblCanedHeader
    (CanedID/Desc/Name/Make/Model/EarlyYear/LateYear), tblCanedLabor
    (EstTime/LaborRate/LaborTotal/LaborTaxable), tblCanedParts
    (Quantity/Price/PartID/PartTaxable/…).
- **ERRS canned module** (read): CannedJobsService (list, gridPage,
  detail, blowUp, saveCannedJob, addLine, **copyToWorkOrder**,
  copyToEstimate), CannedJobsPageController routes, CannedJobsApiController,
  templates `internal/pages/canned/{list,detail,form,blowup,splash}`,
  `WorkOrderPageController` detail + the pre-existing
  POST `/workorders/{id}/canned` apply entry.
- **Import mapping** (read, `AutosImport.java`): canned_jobs.code
  carries the legacy CanedID verbatim; description=Desc, name=Name
  (the legacy "Quick Code" label), manufacturer=Make, model=Model;
  lines: part → Quantity/Price, labor → EstTime/LaborRate into
  `unit_price_override`; LineNo verbatim; the legacy taxable flags are
  NOT imported (canned_job_lines has no such columns).
- **Dev DB** (`errs_db_2`, shop 363, re-verified at probe time):
  `canned_jobs` = **279**, `canned_job_lines` = **270** (kinds: part
  189, labor 45, sublet 18, fee 18). Counts moved since the dispatch
  note (264/257) — quoted from this probe, not the queue item.
- **Live probe**: private instance on 8093 (dev profile, loopback)
  from this worktree; 8090/8091/8092 untouched; instance stopped after
  the probe; fixture rows (WO 25034, canned job 356) deleted in SQL.

## Established semantics (the research answers)

1. **The dialog's two price columns are PARTS total and LABOR total,
   not cost vs retail.** Legacy `qryCannedList` carries
   `currencytozero(PartsTotal4) AS Parts, currencytozero(LaborTotal)
   AS Labor` over `tblCanedHeader LEFT JOIN qryCannedTotals`. Verified
   against the DB with per-kind `SUM(quantity × unit_price_override)`:
   161991PMIA 195.41/540.00, Light Tower Pmi - B 129.64/101.25,
   TIGER TUG PMI - B 155.77/270.00, TUG PMI - B 160.82/270.00,
   DOLLY PMI 0/67.50, ROLLERS 0/135.00, PMIB 0/0 — every capture row
   matches exactly (blank column = the kind has no lines).
2. **Cost vs retail is not representable in a canned job.** The
   schema carries ONE price per line (`unit_price_override` = legacy
   tblCanedParts.Price / tblCanedLabor.LaborRate — the sell-side
   fields that feed tblWOParts.Price / tblWOLabor.LaborRate on the
   WO); tblCanedParts has no Cost column. WO-line cost resolves from
   the parts catalog at pick/issue time (kb/06), which is why the
   existing copyToWorkOrder writes description-only part lines.
3. **Accept copies LINES (append), quantities and prices AT APPLY
   TIME from the canned line** — part lines → work_order_parts
   description-only (part_id NULL, no inventory movement at apply),
   quantity + unit price from the canned line; labor lines →
   work_order_labor with estimated_hours = the canned quantity
   (legacy EstTime) and hourly_rate = unit_price_override (legacy
   LaborRate). Repeating Accept appends again (legacy append, no
   dedup). Taxable flags apply false because the import drops them.
4. **Search For** = description contains (legacy frmCannedSelect
   `txtFind` predicate); rows ordered by Name (qryCannedList).
5. **Quick Code** = the canned job's code (legacy txtCannedQC keyed on
   CanedID; the importer maps CanedID verbatim into canned_jobs.code);
   applying it copies the same lines as Accept.

## CONFIRMED & FIXED

- **84d0163** feat(canned-wo): the WO detail toolbar's **Use Canned
  Job** button (legacy caption "Use Canned Job") replaces the interim
  select+Apply picker and opens **/canned/select?wo=**, the Select
  Canned Job window (`templates/internal/pages/canned/select.html`):
  legacy toolbar Add a Canned Job / Canned Job Detail / Accept Canned
  Job / Exit, Search For filter, the legacy green band header
  ("Please select a Canned Job", via one ADDITIVE a2k.css rule
  `th.a2k-good`), and the grid columns Code / Description / Name /
  Equipment / Parts / Labor with a radio pick. Accept and Canned Job
  Detail submit through POST /canned/select; Accept reuses the
  established `CannedJobsService.copyToWorkOrder` (apply logic not
  duplicated). The **Canned Job Quick Code** panel's disabled kb/13
  delta input is replaced by a working form
  (POST `/workorders/{id}/canned-quick-code` →
  `CannedJobsService.applyByCode`: active-code lookup, miss/deactivated
  = 400, apply = copyToWorkOrder). The now-unused `cannedJobs` model
  feed on WO detail was removed; the old POST
  `/workorders/{id}/canned` route stays wired for its existing callers.
- Verified: `CannedWoSelectTest` 5/5 green; live 8093 probe — window
  renders band/columns and row totals 21.00 / 60.00 (2×10.50, 1.5×
  40.00, comma/point formatted), Accept 302 → /workorders/{id} with
  the lines on the WO, quick-code 302 with miss = 400, search
  negative control (`q=zzznomatch`) = 0 rows + empty band; fixtures
  deleted afterwards.
- **65db208** test(canned-wo): regression battery — accept copies the
  expected parts+labor lines at apply-time prices (and part_id NULL
  per the on-hand policy), quick-code applies by code (miss 400,
  blank 400, deactivated 400), search filters with a negative control,
  closed-WO State gate (409 + disabled window), legacy toolbar/
  columns/quick-code pins on the rendered pages.

## CONFIRMED-NOT-FIXED

- **Apply drops the canned line references and taxable flags.**
  copyToWorkOrder writes description-only part lines and null
  labor_code_id; legacy tblCaned* carry PartID/LaborTypeID/PartTaxable/
  LaborTaxable. Pre-existing established semantics (the on-hand comment
  + kb/06 pick/issue policy justify it; the import drops the taxable
  flags anyway) — left as-is, verified against engine behaviour.
- **Sublet/fee canned kinds apply as description-only PART lines.**
  copyToWorkOrder lumps every non-labor kind into addPart. The legacy
  canned schema has no sublet/fee kinds, so there is no parity target;
  the 18+18 sublet/fee lines in the dev DB are ERRS-created. Left as-is
  (product question in HANDOFF).
- **The WO menu bar's "Use a Canned Job" still anchors to #wo-editform**
  (the toolbar band) instead of deep-linking the window. The menu-bar
  hunk is outside this lane's declared hunks (toolbar action +
  quick-code field only); the anchor still lands on the new button.

## SUSPECTED

- **The legacy quick-code event is not recoverable from the string
  dump.** Row source 83226 shows canned-lines queries keyed on
  `frmWODetail.txtCannedQC`, which reads like a preview pane as much
  as an apply. The mission mandates apply-on-type; if Jesse expects a
  preview (or window-open), the change is one route + template.
- **Quick-code code matching is case-insensitive** via the DB
  collation (legacy codes are numeric CanedIDs; ERRS-created codes like
  `TESTCAN-…` would match regardless of case). Accepted, but noted.

## HANDOFF

- Product decisions (never unilateral):
  1. Quick-code **applies silently on submit** (form POST → redirect
     back to the WO) vs opening the Select window pre-filtered — the
     legacy event procedure is unrecoverable; silent apply implemented
     per the mission's task (4).
  2. Accept **appends** lines on every apply (legacy append; no
     dedup/replace/warn) — confirm whether a repeat apply should warn.
  3. Sublet/fee canned kinds mapping to part lines on apply (see
     CONFIRMED-NOT-FIXED) — should Accept map sublet →
     work_order_sublets and fee → charges instead?
  4. Taxable flags: canned lines apply non-taxable because the import
     drops tblCaned* taxables — should the canned schema carry them?
- Out-of-domain findings:
  - `AutosImport` canned mapping drops tblCanedParts FET / CoreDep /
    HazWasteCharge and the taxable flags; legacy qryCannedTotals sums
    `Price + FET + CoreDep + HazWasteCharge`, so ERRS dialog totals and
    apply prices exclude those surcharges. Import lane owns.
  - detail.html menu-bar anchor (`#wo-editform`) and the retained
    POST `/workorders/{id}/canned` route (still exercised by
    PortableReportsPopulatedTest) — integrator may repoint/remove.
  - detail.html hunk-split at merge with fx-wo-detail-grids-display +
    fx-wo-complaint-hrs-routing: this lane's hunks are the toolbar
    canned button, the quick-code panel and nothing else; the
    grids/clamp CSS and the complaint box are untouched.

## PRE-EXISTING FAILURES

Suite under the lock: **863 run, 2 failures** — both re-run alone and
re-run alone at base 46326a7 (throwaway worktree), i.e. pre-existing
and unrelated to this lane:

- `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`
  ("planted Cash tender is inside the bucket").
- `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142`
  ("open grid must render the legacy wording, not a token").

Everything else green, including CannedWoSelectTest (5/5), EngineCannedTest
and the canned list/grid/blow-up/validation suites.