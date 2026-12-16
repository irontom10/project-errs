# FIXES-FK.md — QA-8 lane: FK-existence sweep (remainder)

Scope: the item queued across QA-5/QA-6/QA-7 OPEN sections — "FK-
existence sweep remainder: parts/labor/sublets/charges/punch/
invoices/payments line paths". Reference-existence checks on write
paths in the line-path services (engine + module services) for parts,
labor, sublets, charges, WO vehicle/technician refs, invoice/AR,
payments/AP, punch — plus their tests. Canonical pattern: `ad127d4`
(QA-5/F7 lane): missing FK references on create rejected as 400
Validation at the service edge, existence-only checks, soft-deleted
rows and the import path untouched. Branch `worker/fk-sweep` (base
224014b, QA-7 merged). Local commits only — never pushed.

Verification: full suite under `flock -w 7200 /tmp/errs-tests.lock
./mvnw test` — **472/472 green** (464 at the QA-7 merge + 8 new
tests, zero failures). Live battery on the dev instance (port 8091,
8090 untouched; keepalive loop, killed by PID): 18 probes — 5
fixtures, 8 fix-path probes (all 400), 3 baselines (all 200), 4
HANDOFF probes (all 500, confirmed), 1 cleanup (200). QA-6 F8
zero-row lesson honored: every "clean" declaration carries a
fixture-backed baseline; no path declared clean on zero rows.

No new shared-SQL surface (only `SELECT COUNT(*)` existence probes —
H2/MySQL-neutral); no migration, template, CSS or PortableStore
changes. `logs/` (battery script + instance log) left untracked.

## Inventory (grep-derived, every in-domain INSERT site)

| Path | Refs (FK) | Status |
|---|---|---|
| `WorkOrderService.createWo` | customer/asset/employee | QA-5/F7 done |
| `WorkOrderService.addLabor` | labor_code_id, employee_id | **FIXED** (2c0055b) |
| `WorkOrderService.addPart` | part_id (pre-validated), vendor_id | **FIXED** vendor (2c0055b) |
| `WorkOrderService.addSublet` | vendor_id | **FIXED** (2c0055b) |
| `WorkOrderService.addCharge` | none beyond the locked WO | clean (probe 200) |
| `WorkOrderService.assignTechnician` / `changeVehicle` | employee / asset | clean — pre-validated (probe 400) |
| `WorkOrderService.insertInvoice` + `copyInvoiceLines` | customer/wo/invoice source refs | clean — internal copies, refs structural by construction (lifecycle tests) |
| `EstimateService.createEstimate` | customer/asset | QA-5/F7 done |
| `EstimateService.addLine` | part_id, labor_code_id | **FIXED** (42dd662) |
| `ArService.postPayment` | customer_id; allocation invoices | **FIXED** customer (40cbf9b); invoice pre-validated ("unknown invoice") |
| `ApService.postBill` / `payBills` | vendor, PO, PO line, part, bill | clean via the app path — see CONFIRMED-NOT-FIXED |
| `ApService.receivePoLine` | PO line (+ its part) | clean — line validated, part FK-enforced at PO-line insert |
| `EmployeesService.punch` | employee, work_order | QA-6/F9 done (EngineEmployeesTest) |
| `LaborService.putPrice` | labor_code, price level | clean — requireCode + level resolution (probe 400) |
| `InventoryService.record` callers (adjust / consumeForWoPart / reverseConsumption / receivePoLine) | part, PO line, WO part, location | clean — every call edge validates; adjust probe 400 |
| `CannedJobsService.addLine` | part_id, labor_code_id | broken — out of domain → HANDOFF |
| `PurchasingService` line insert | part_id | broken — out of domain → HANDOFF |
| `PartService.create/update` | category_id | broken — out of domain → HANDOFF |

Static audit clean (no probe owed): `PartService` addAlias/
addVendorPart/addKitComponent/writePrices (requirePart + vendor +
level-code checks); `VehicleCatalogService`/`ZipCodeService`/
`VendorService` requireExists; `LaborService.createCode` track
validation; `VehicleServiceDueReport`-era module services.

## CONFIRMED & FIXED

### 1. WO line-path refs (commit 2c0055b)

Red: `EngineWorkorderTest.missingReferencesOnLinePathsRejectedAtThe
Edge` — bogus laborCodeId/employeeId (labor line), vendorId (part
line + sublet line) each returned Invariant 500 ("database failure")
via the raw FK violation (fk_wo_labor_code / fk_wo_labor_employee /
fk_wo_part_vendor / fk_wo_sublet_vendor). Green 9/9.

Fix: `requireRef` existence checks in-tx before INSERT in
`WorkOrderService.addLabor` (labor_codes, employees — nullable refs),
`addPart` (vendors; part_id was already edge-validated by the
stock_item lookup — confirmed with a bogus-partId probe) and
`addSublet` (vendors). Existence only; QA-5/F7 convention. The
charges path carries no refs beyond the locked WO — the seeded-WO
charge probe (200) proves it binds (zero-row lesson).

Also in the commit: fixture-backed happy paths
(`existingLineReferencesStillInsert` — real labor code + employee +
vendor + non-stock part all insert 200; a reject-everything fix would
fail it) and `technicianAndVehicleRefsRejectedAtTheEdge`
(assign/changeVehicle confirmations, already clean).

Live re-verified on 8091: labor laborCodeId/employeeId, parts
vendorId/partId, sublets vendorId → 400; charges + ref-less labor
baselines → 200.

### 2. Estimate line-path refs (commit 42dd662)

Red: `EngineEstimateTest.missingLineReferencesRejectedAtTheEdge` —
bogus partId/laborCodeId on estimate lines returned Invariant 500 via
fk_est_line_part / fk_est_line_labor. Green 6/6.

Fix: `requireRef` in `EstimateService.addLine` (helper already in the
class from QA-5/F7). Ref-less kinds (sublet/fee/discount) keep the
200 baseline (fee probe), and a fixture-backed real-labor-code line
inserts 200. Live re-verified: both probes 400, fee baseline 200.

### 3. AR payment customer ref (commit 40cbf9b)

Red: `EngineAccountingTest.missingCustomerOnPaymentRejectedAtTheEdge`
— a nonexistent customerId on `postPayment` fell through to the FK
violation (fk_customer_payment_customer) and surfaced as Invariant
500 ("payment insert failed"). Green 8/8.

Fix: `requireRef` helper added to `ArService` (mirrors the
WorkOrder/Estimate/Employees convention) + customer existence check
in-tx before the payment INSERT. The allocation invoice ref was
already edge-validated ("unknown invoice") — confirmed in the same
test with a real customer + bogus invoice → 400. Happy path stays
`paymentAllocationClearsBalance` (200). Live re-verified: 400.

### Confirmation tests (commit 5542747 — no fix owed)

Green first-run (probe passed = path clean):
- `EngineApTest.missingBillReferencesRejectedAtTheEdge` (8/8):
  bogus part ref, bogus PO, bogus vendor on pay — the ApModuleService
  edges (requireVendor/requirePo/requirePart) already reject.
- `EngineInventoryTest.missingPartOnAdjustmentRejectedAtTheEdge`
  (6/6): bogus partId → Validation 400, no movement row.
- `EngineLaborTest.laborPriceMissingRefsRejectedAtTheEdge` (5/5):
  bogus labor code + bogus price level → 400.

## CONFIRMED-NOT-FIXED

- **ApService engine-edge refs unvalidated in the engine itself.**
  `postBill` (vendorId, purchaseOrderId, BillLine part/po-line refs)
  and `payBills` (vendorId) carry no checks inside `ApService`, but
  its only callers (`ApModuleService.createBill`/`pay`, verified by
  grep) validate vendor/PO/part at the module edge, and
  `BillLine.purchaseOrderLineId` is always null from the module. No
  app-reachable gap — left as-is; noted for the integrator in case a
  future engine-only caller appears.
- **Dead FKs (no write path):** `time_entries.work_order_labor_id`
  (fk_time_wo_labor — punch inserts only employee/work_order) and
  `work_order_authorizations.recorded_by_user_id` (fk_wo_auth_actor —
  no INSERT site exists). Nothing to validate; reported only.

## SUSPECTED (product decision — do not fix)

- QA-5 OPEN carried forward: creates against SOFT-DELETED references
  succeed (existence-only COUNT passes). All new checks in this lane
  follow the same existence-only convention; the product decision on
  rejecting soft-deleted refs remains open.

## HANDOFF (out-of-domain findings — probed, confirmed 500, NOT fixed)

- **`CannedJobsService.addLine`** — canned_job_lines part_id /
  labor_code_id carried raw into INSERT; bogus refs → fk_canned_lines_
  part / fk_canned_lines_labor → Invariant 500 ("canned job line add
  failed"). Live probes: both 500. Same bug class; canned jobs are
  not in this lane's domain list.
- **`PurchasingService` line insert** — `normalizeLine` resolves a
  part NUMBER to a validated id, but a raw `partId` + description is
  accepted unvalidated → fk_po_line_part → Invariant 500. Live probe:
  500. (A bogus partId WITHOUT a description happens to 400 via the
  missing-description guard — misleading message, same root.)
- **`PartService.create/update`** — `category_id` → part_categories
  carried raw (validate() checks neither) → fk_parts_category →
  Invariant 500 via duplicateOrInvariant. Live probe: 500. The
  categories/codes cluster is the QA-7 OPEN untouched cluster.
- Static audit, clean (no probes owed): PartService addAlias /
  addVendorPart / addKitComponent / writePrices (all validated);
  VehicleCatalogService, ZipCodeService, VendorService requireExists.

## PRE-EXISTING FAILURES

None. Suite 472/472 in one run. The QA-OFFICE flake catalog
(`EngineJournalTest.concurrentPostersNeverCollideOnEntryNumber`,
`EngineReportsArMktFixTest.mailingLabelsAndPostcardsUseBilling
Address`) did not recur.

## COVERAGE

Inventory grep over all in-domain INSERT sites (16 services/paths
accounted); 3 red-green fixes + 3 confirmation tests (+8 suite
tests); live battery 18 probes on 8091 (dev profile, fixtures tagged
QA8FK, WO deleted in cleanup); suite 472/472. Commits: 2c0055b,
42dd662, 40cbf9b, 5542747 + this report. No push.
