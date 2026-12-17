# PARITY-WO.md — round 8 parity lane: work orders / estimates report

Scope: the assigned Autos2000 feature-parity gaps on
`worker/parity-wo-estimates` (base b8303c1, 9 commits, never pushed):
estimate revisions, per-WO print orders, the per-WO profit window,
labor reminders, the standard-recommendations library, OC customer
add/edit dialogs, the safe-sub / parts-sub investigations, and the
two FIXES-WONEW handoff leftovers. Domain ownership honored: changes
confined to `internal/workorder/**`, `internal/estimate/**` (untouched
this round), `internal/reminders/**` (one additive service method),
their templates/tests, `internal/reports/wo/**` (unchanged), and
`MigrationRunner` + one new `db/*-migration-0NN.sql` for the one table
the library genuinely needs. No edits to parts/purchasing/vendors/
accounting/inventory/AP/customers/system modules, no PartService
edits, no shared chrome/CSS/fragments, no build files, no other
lanes' reports. No `a2k.js` / `a2kbase.html` changes were needed —
every workflow is page-scoped.

Verification: 32 new tests (2+1+5+3+3+5+6+7 per feature), each
red-green before its commit; the full locked suite
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test` is **530/530 green**
(498 round-7 baseline + 32 new; log
`/tmp/opencode/full-suite-r8wo.log`, exit 0, BUILD SUCCESS, no
failure-hiding pipes). Real-browser probes (Playwright 1.59.1 driving
system Chromium 159) against a private dev instance on port 8092
(dev profile, loopback-only): **20/20 PASS, zero console errors**.
Screenshots + results land outside the repo in
`/home/irontom10/.hermes/cache/scratch/opencode/parity-wo-shots/`
(8 PNGs + `results.json`); probe script
`/tmp/opencode/probe-parity-wo.js`. All probe fixtures (OC customers,
maintenance plan/reminder, revision rows, library row) were removed
from the dev DB afterwards; the 8092 instance is stopped; the tree is
clean.

## FORM STATUS

### frmWOEstRev — estimate revisions — IMPLEMENTED (d4da0f3)

GET/POST `/workorders/{id}/estimate-revisions` +
`estimate-revisions.html`, live from the WO detail "Work Order"
dropdown. Stored against the existing `work_order_authorizations`
table — no migration: kb/03-db-schema.md:30 maps legacy
tblWOEstRev onto it, and the legacy OrigAmt/RevisedAmt pair is the
old_approved_amount/approved_amount pair; Date()/Time() map to the
CURRENT_TIMESTAMP(6) authorization stamp. Legacy validation reproduced
exactly ("You must first enter a Revised amount.", also for negatives);
the contact-method control is the fixed legacy list
(By Phone/By Fax/In Person/By Mail, blank defaults "By Phone",
anything else 400 Validation); `revisionDefaults` pre-fills ApprovedBy
from the customer's "Last, First" person name and Phone from the
primary customer_contacts phone (frmWOEstRevAdd defaults). WoEstRevisionsReport
repointed at the live surface. Evidence: WorkOrderEstimateRevisionsTest
(5), probe section A (`revisions-window-opens`,
`revision-posted-and-listed`), `estimate-revisions.png`.

### frmWOPartsPrintOrder / frmWOLaborPrintOrder — IMPLEMENTED (2f0cc3a)

GET `/workorders/{id}/print-order?kind=parts|labor` +
`print-order.html` (errs-paper print doc), wired from both the parts
and labor line panels and the Work Order dropdown. Honest delta: the
legacy POrder column has no ERRS counterpart — the work order
line_number IS the per-WO print order (documented on the page).
Evidence: WorkOrderPrintOrderTest (3), probe section B
(`parts-print-order-page`, `labor-print-order-page`,
`detail-links-print-orders`), `print-order-parts.png`,
`print-order-labor.png`.

### frmWOProfit / frmWOProfitAll — IMPLEMENTED (3d926bf)

GET `/workorders/{id}/profit` + `profit.html` mirroring the frmWOProfit
field formulas (PartProfit = PSell−PCost, LaborProfit = LGross−EmpCost,
WOProfit = sum, IIf(den=0,1,...) percentages). The WO detail
"View Gross and Net Profit" menu item opens it (menu() "Profit" keeps
the marketing ProfitDetailReport for the ProfitAll surface). Honest
deltas documented on the page: employees carry no pay rate, so labor
cost = 0 and labor profit carries labor retail (the same consolidation
as the marketing ProfitDetailReport); the legacy
"Do NOT Include Hazard, Core, or FET Charges" note is carried; sublet
cost sums separately (no Totals component). Evidence:
WorkOrderProfitTest (3), probe section C (`profit-window-fieldset`),
`wo-profit.png`.

### frmWOLaborReminders — IMPLEMENTED (654c6f4)

GET `/workorders/{id}/labor-reminders` + `labor-reminders.html`,
opened from the WO detail System dropdown. The labor-line list filters
by labor code (legacy cboLaborID → labor_codes); the reminder list is
the legacy "Customer Reminders List" scoped by the WO's
CustomerID/VehicleID (corpus 12411) with the Due Between from/to
predicate (corpus 81837); `ReminderService.byCustomerAndAsset` is the
additive reminders-module method. A vehicle-less WO widens to the
customer's reminder set (documented fallback); from>to keeps the 400
Validation contract, unknown WO keeps 404. Honest deltas documented
on the page: the legacy per-labor-type interval schedule tblCRLabor
(Days/Miles/AtWith/Run) has 0 rows in the shop MDB and no ERRS schema
counterpart, so no due computation is rendered; the legacy
txtMileage/txtMonths inputs key tblWorkorders.WMiles/WMonths, columns
ERRS work orders do not carry. Evidence:
WorkOrderLaborRemindersTest (6), probe section E
(`labor-reminders-window`, `due-between-in-range-keeps-row`,
`due-between-out-of-range-drops-row`), `labor-reminders.png`.

### frmStrdRec / frmStrdRecQL — IMPLEMENTED (9606e0a, migration 0019)

Standard recommendations library: migration 0019 creates
`standard_recommendations` (shop_id + rec_title VARCHAR(50) +
rec_detail VARCHAR(255)) — the legacy tblStandardRecommendations
counterpart (kb/03-db-schema-raw.sql:1009 RecID/RecTitle/RecDetail;
corpus 29520 row source). Empty on purpose: 0 rows in the shop MDB.
`StandardRecommendationsService` + `StandardRecommendationsController`
give list/create/update/delete with the legacy field caps as 400
Validation and unknown ids as 404; the WO detail recommendations panel
links the window. The title/detail search box stands in for the
frmStrdRecQL convenience query — the shared lstPRTypes quick-list
component has no form definition in the corpus (documented on the
page). Evidence: WorkOrderStandardRecommendationsTest (7), probe
section F (`library-window-opens`, `library-add-listed`,
`library-delete-removes`), `standard-recommendations.png`.

### frmOCCustomerAdd / frmOCCustomerEdit — IMPLEMENTED (4361a01)

GET/POST `/workorders/oc/customers(/new|/{id})` + `oc-customer.html`;
"Add OC Customer" toolbtn on the counter tab; the counter wizard's
Add Customer opens the same dialog. The legacy ccboTypeID/ccboSourceID
dropdowns are reproduced with the shop's actual row values (tblCustomerTypes
4 rows / tblSourceofCustomer 5 rows; corpus 2645-2651 + 115771).
Honest delta: the field-level form dump is not in the corpus — only
the two dropdowns are evidenced — so the dialog reuses the generic
customer field set (the same fields the WO wizard's Add Customer
opens) plus the legacy type/source selects. Create/update delegate to
the read-only CustomerService; redirect target is the OC context home
`/workorders/tickets?tab=counter`. Evidence:
WorkOrderOcCustomerTest (5), probe section D (`oc-add-dialog-opens`,
`oc-add-legacy-dropdowns`, `oc-create-returns-to-oc`,
`oc-customer-found-in-list`, `oc-edit-prefills-legacy-values`,
`oc-edit-persists`), `oc-customer-add.png`, `oc-customer-edit.png`.

### frmWOSafeSub — HANDOFF (investigation, no code)

kb/15:439 already records it ORPHAN (no mapped menu path) with
tblWOSafe "not imported (kb/13 out-of-scope)". This round's
investigation confirms the blockers are real and external to the
lane: (1) the import scope (kb/13:116) lists tblWOSafe (inspections)
as not-imported — an owner decision, and the dev DB has no tblWOSafe
counterpart rows at all (the 4 legacy MDB rows never landed);
(2) the ERRS counterpart schema exists (`inspections`,
portable-v1.sql:526) but `inspection_template_id` is NOT NULL while
the shop DB holds 0 inspection_templates and 0 inspections — a safety
dialog would need a template library surface first, which is outside
this lane's ownership. Smallest honest fallback: documented here, no
inert control added. Unresolved live questions for the owner: whether
the 4 tblWOSafe rows matter to the shop, and which lane owns the
inspection-template library.

### frmWOPartsSubFuckedUp — IMPLEMENTED via siblings (no reproduction)

Legacy developer leftover (junk name; kb/15:429 "legacy junk-named
subform; no ERRS counterpart", kb/08 §10 defect register covers the
must-not-reproduce anomalies). The siblings frmWOPartsSub /
frmWOPartsSub1 / frmWOPartsSubBlowUp were verified by the prior e2e
campaign (ccboMechanic/ccboPartID/ccboEmployeeID dropdown sets
corpus 2915-2935), so the FuckedUp variant needs no separate ERRS
surface. Documented, not built.

### FIXES-WONEW handoff leftovers — IMPLEMENTED

(a) Effective customer name in the WO list grids — 86293b4
(WorkOrderGridEffectiveNameTest, 2 tests): `COALESCE(NULLIF(c.company_name,
''), TRIM(CONCAT(...)))` everywhere, OpenTickets.CUSTOMER reused.
(b) POST /workorders fake customer keeps 400 Validation — ee80da3
(WorkOrderWizardTaxDefaultsTest +1 test): `customers.get(id)` NotFound
defers so the engine requireRef renders the canonical 400.

## MIGRATIONS

One: `db/standard-recommendations-migration-019.sql` (registry 0018 →
0019; idempotence probe `SELECT rec_title FROM standard_recommendations
LIMIT 1`). Created empty — the library is 0 legacy rows. No other
schema change was required: estimate revisions reuse
`work_order_authorizations`, print orders reuse `line_number`, the
profit window is read-only, labor reminders reuse the reminders
family.

## TEST TOTALS

- Baseline (round 7): 498/498.
- This lane: +32 — WorkOrderGridEffectiveNameTest 2,
  WorkOrderWizardTaxDefaultsTest +1, WorkOrderEstimateRevisionsTest 5,
  WorkOrderPrintOrderTest 3, WorkOrderProfitTest 3,
  WorkOrderOcCustomerTest 5, WorkOrderLaborRemindersTest 6,
  WorkOrderStandardRecommendationsTest 7.
- Full locked suite: **530/530 green**, exit 0, BUILD SUCCESS
  (`/tmp/opencode/full-suite-r8wo.log`).
- PRE-EXISTING FAILURES: none — the round-7 baseline was green and
  every failure surface this round was red-green fixed before commit.

## PROBE EVIDENCE

`results.json` + 8 full-page screenshots in
`/home/irontom10/.hermes/cache/scratch/opencode/parity-wo-shots/`:
estimate-revisions.png, print-order-parts.png, print-order-labor.png,
wo-profit.png, oc-customer-add.png, oc-customer-edit.png,
labor-reminders.png, standard-recommendations.png. The probe drives
real clicks/forms/filters through Chromium (menu dropdown open, revision
POST, print pages, profit fieldset, OC add→list→edit→persist, labor
Due Between in/out of range, library add→delete) and asserts zero
console errors — the last fix (10a7f6f) added the favicon link to the
two lane-owned print docs, which had been the only 404.

## UNRESOLVED LIVE QUESTIONS (VM coordinator-owned tonight)

1. frmOCCustomerAdd field-level dump — only the two dropdowns are
   evidenced; if the live form shows more fields, the OC dialog grows
   from the corpus dump.
2. frmStrdRecQL quick-list component (lstPRTypes) — no form definition
   in the corpus; the search box is the documented stand-in.
3. tblWOSafe's 4 legacy rows — whether they need an import path (owner
   call, kb/13 scope) and which lane owns inspection templates.