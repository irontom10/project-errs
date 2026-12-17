# FX-BILL-DETAIL — QA probe: AP bill detail / bill lifecycle

Lane: `worker/fx-probe-bill-detail` · Queue item: fx-probe-bill-detail ·
Date: 2026-12-17 · Domain: the accounts-payable bill lifecycle —
`ApPageController`, `ApModuleService`, `ApApiController`, the engine
`ApService` (bill posting + payment allocation), the six AP templates
(`list`, `billdetail`, `billform`, `payform`, `payments`, `sublets`)
and the AP tests. Closes the bill-detail item under QA-7.

## Headline

**One profile-divergent defect, confirmed and fixed** (`39ec314`):
allocating the same bill twice in one payment answers **400 Validation
on MySQL** but **500 Invariant on H2** — the engine's duplicate catch
matches MariaDB error 1062 only, while H2 reports 23505. Fixed at
module entry (`ApModuleService.pay` pre-check), profile-neutral, RED
test first. The live dev battery (**82 probes, 0 fail**, MySQL shop
363) and the new portable H2 battery (`PortableApBillLifecycleTest`)
are both green; the full suite is **843 tests, 0 failures, 1 error**
— the documented pre-existing banking-lane collision (fixed on
`main`, not in this base). Every canonical edge class (F4 width, F7
requireRef, F8 raw-vs-typed bind, F9 parse) was checked against the
module on both profiles and holds. One API/page contract asymmetry
recorded as OBSERVED (not auto-fixed — product shape), the remaining
engine-level 1062-only catches go to HANDOFF (out of lane ownership,
race-only exposure after the module fix).

## Surfaces enumerated (source audit)

- Pages: `/ap` (bill grid), `/ap/bills/{id}` (detail head + lines +
  allocations), `/ap/new` (bill entry), `/ap/payments` (payment
  history grid), `/ap/payments/new` + `POST /ap/payments` (payment
  entry with per-bill apply/amount), `/ap/sublets` (sublet grid).
- API: `/api/v1/ap/bills` (GET list / POST create 201),
  `/api/v1/ap/bills/{id}`, `/api/v1/ap/payments` (GET / POST 201),
  `/api/v1/ap/vendors/{id}/open-bills`.
- Engine: `ApService.postBill` (Dr `apExpense` slot default 5000 /
  Cr AP 1060, balanced double entry), `payBills` (Dr AP / Cr Checking
  1000, per-bill cumulative ceiling, reference idempotency).
- Legacy anchors: AP menu `acViewAP`/`acAddAP`/`acDetailAP`,
  `frmAPHeader`/`frmAPList`/`frmAPPayMult`, `tblAPDetail`/
  `tblAPPayments` (kb corpus mapping done in-lane).

## Surfaces probed (verdicts)

Live dev battery (`/tmp/fx-probe-bill-detail/battery.py`, 82 probes,
no-redirect opener, SQL ground truth via `docker exec errs-engine-db`,
shop-363 fixtures re-derived at probe time, tagged `FXPBD`, SQL
cleanup verified residue=0):

| Family | Probes | Verdict | Note |
|---|---|---|---|
| `/ap` list | 13 | PASS | status partition paid/void/all/open, pager `Last`=ceil(73/10)=8 parity vs SQL, `q=zzznomatch` empty state, SQL/XSS-hostile q, API/SQL partition parity (all=97 open=73 paid=24) |
| `/ap/bills/{id}` detail | 10 | PASS | posted+invoice (heading carries invoice, no raw PK — `ApIdentifierLeakTest` regression verified live), paid+allocations, no-invoice generic title, cross-shop 404, missing 404, non-numeric 400, negative/zero 404 |
| `/ap/new` form | 4 | PASS | 200, vendorId deep link, missing vendor 404, garbage 400 |
| bill create writes | 18 | PASS | valid 302; no lines / garbage billDate / garbage dueDate / missing vendor / garbage vendorId / missing PO / unknown part / zero qty / negative qty / negative unit cost / 501-char desc / 101-char invoice / zero-total line / blank desc → clean 400; at-width 100-char invoice and 500-char desc → 302 |
| payment contract | 15 | PASS | zero / over / under allocation, unknown bill, other vendor's bill, missing ref / method / paidAt, garbage paidAt / amount → clean 400 (never 500); valid 302 (blank amount = sum of allocations); duplicate reference → 409; over-pay fully-paid bill → 400 ceiling; history finds the reference |
| `/ap/sublets` | 5 | PASS | 200, empty state, cost:desc + woNumber:asc sorts, hostile q |
| API family | 17 | PASS | JSON shapes, status partition parity, `q=zzznomatch` total 0, detail lines/allocations, missing 404 / non-numeric 400, open-bills + missing vendor 404, payments list, form-encoded POST → 415, `Accept: form` → 406 |

Portable H2 battery (`PortableApBillLifecycleTest`, `--experiment`
launch, CSRF-aware, SQL ground truth read back from the app's own
H2 DataSource): full lifecycle on H2 — vendor → bill (page + API JSON
201) → detail → payment contract (zero/over/under/unknown/missing
400s, intra-list duplicate 400, valid 302/201, replay 409, ceiling
400) → open-bills balance → partition parity; journal verified
balanced with the 5000 Dr / 1060 Cr bill entry and apExpense slot
default. **Green after the fix; RED on the intra-list duplicate probe
(500) before it.**

## Edge-class coverage (canonical reference)

- **F4 (width vs schema)** — clean. Every AP column is identical
  between MySQL `information_schema` and `portable-v1.sql`: invoice
  VARCHAR(100), line description VARCHAR(500), quantity DECIMAL(18,4),
  unit cost DECIMAL(19,4), payment/allocations DECIMAL(19,2), method
  VARCHAR(30), reference VARCHAR(150) with the module capping at the
  derived journal key (`VENDOR-PAYMENT-` + ref = 120 → cap 105).
  Module caps match the schema exactly; at-width inputs accepted
  (302/201) on both profiles, over-width rejected 400 on both.
  `Money.product` rounds to 2dp HALF_UP once per line, so
  `subtotal == sum(line_total)` exactly; the `fitWidth(19,4)` guard
  on `line_total` is an integer-width check, not a scale change.
- **F7 (requireRef)** — clean. `requireVendor`/`requirePo`/`requirePart`
  validate references at the write edge (dangling → 400 Validation);
  resource GETs 404 (bill detail cross-shop/missing, vendor sub-views);
  the bill-detail PK-leak protection (`ApIdentifierLeakTest`) verified
  live (heading carries the invoice, no raw PK in markup).
- **F8 (raw-vs-typed bind)** — clean on the write path: all inserts
  bind typed values (`java.sql.Date`/`Timestamp`, `setLong`,
  `setBigDecimal`, `setNull(Types.BIGINT)` — verified in
  `ApService` + `JournalPoster.insertEntryBound`, exercised green on
  H2). Read-path MySQL-isms (`TIMESTAMPDIFF`/`CURDATE`/`DATE()`/
  `CONCAT`) verified supported under the portable `MODE=MySQL` H2
  (empirical check on H2 2.4.240). **One divergence found and fixed**
  — see CONFIRMED & FIXED.
- **F9 (date/number parse)** — clean. Garbage billDate/dueDate/paidAt
  and unparseable quantity/unitCost/amount all answer 400 Validation
  at the edge on both profiles (batteries).

## CONFIRMED & FIXED

**`39ec314` fix(ap): reject the same bill twice in one payment at
module entry.** Allocating the same bill twice in one payment (PK
`vendor_payment_allocations(vendor_payment_id, vendor_bill_id)`) is a
caller error. `ApService.allocateBill` catches MariaDB error 1062 and
reclassifies it to Validation, but H2 reports **23505** — the catch
misses and the collision surfaces as `Invariant` → **500** on the
portable (DEFAULT) profile where MySQL answers **400**. Reachable via
`POST /api/v1/ap/payments` with `allocations:[{vendorBillId:X},
{vendorBillId:X}]` (explicit amounts that pass the ceiling check; the
page form renders one checkbox per bill, so UI-unreachable; a crafted
repeated `apply=` parameter reaches it too). Transaction rollback
keeps both profiles data-safe; only the error contract diverged.

- RED: `PortableApBillLifecycleTest` intra-list probe — expected 400,
  got 500 pre-fix (verified, single failure).
- Fix: `ApModuleService.pay` rejects a repeated `vendorBillId` in the
  allocation list up front with the engine's own message ("bill X
  already allocated in this payment") → 400 on both profiles. The
  engine file is untouched (no engine→internal dependency exists;
  see HANDOFF for the engine-level canon).
- GREEN: battery + all AP tests (EngineApTest 10, EngineArApTest 16,
  Ap* grid/binding/leak tests 14, EnginePaymentIsolationTest 4,
  PortableApBillLifecycleTest 1) — 48/48.

## CONFIRMED-NOT-FIXED (observed, intentional)

None beyond the fixed defect. The `status=bogus` API behaviour below
is a product-shape finding and goes to HANDOFF per the lane rule.

## HANDOFF (product decisions + out-of-domain)

1. **Engine-level 1062-only duplicate catches** (out of lane
   ownership — `net.errs.engine.*` is not in this lane's owned files).
   After the module fix, the AP deterministic case is covered, but
   the same MariaDB-only pattern remains in:
   `ApService.payBills` (concurrent same-reference replay race: H2
   would answer Invariant 500 where MariaDB answers Duplicate 409 —
   the pre-check catches the sequential case on both),
   `ApService.allocateBill` (backstop only, post-module-fix),
   `ArService` (intra-list duplicate + reference race),
   `EstimateService`, `WorkOrderService`, and
   `JournalPoster.isRetryable` (1062/1169/1213/1205 never match H2
   codes, so concurrent journal-post races lose the retry path on
   portable). Canonical fix: an engine-local unique-key/retryable
   predicate accepting both stores (the `internal.support.SqlErrors`
   helper is the module-side canon; the engine cannot import it
   without creating an engine→internal dependency — either move the
   helper to a shared package or check SQLState 23505 alongside the
   vendor codes).
2. **API status-filter fallback asymmetry** (product shape): the page
   controller validates `status` against {open, paid, void, all} and
   answers 400 otherwise; the API `bills()`/`count()` switch has
   `default -> posted`, so `/api/v1/ap/bills?status=bogus` answers
   **200 with the posted partition** instead of 400. List and count
   stay internally consistent (both fall back identically), so this
   is a contract choice, not a correctness bug: validate API status
   like the page, or document the fallback. Left as OBSERVED per the
   lane rule (no auto-fix).
3. **CSRF asymmetry (informational)**: dev disables CSRF
   (`DevSecurityConfig`), portable enforces it — API integrators must
   send `X-CSRF-TOKEN` on the portable profile (the H2 battery does
   so). Not a defect; recorded so API probes don't misread 403s.

## Legacy parity map

- `frmAPPayMult` Apply parity → payment entry with per-bill
  apply/amount rows; the engine adds the per-bill cumulative ceiling
  and the exact-sum contract (allocations must sum to the payment —
  refunds/credit memos explicitly unsupported, rejected at entry).
- `tblAPDetail` → bill detail (head + lines + allocations); ERRS
  corrections documented in `ApService`: bill posting is a real
  double entry (Dr configured expense slot / Cr AP) instead of the
  legacy net-zero "AP Total Amount" marker pair; orphaned payments
  (64/78 legacy rows) are impossible by construction (FKs + engine
  validation).
- Nav: "Accounts Payable" → `/ap`; report family ap-detail /
  ap-payments / ap-po / ap-purchases / ap-vendor-list /
  ap-vendor-summary untouched by this lane.

## PRE-EXISTING FAILURES

Full suite: **843 tests, 0 failures, 1 error**. The error is the
deterministic banking-lane collision documented in FX-CUSTOMER-
PRICING / FX-VEHICLES — `BankingPageTest
.emptyStatesRenderWithStatusbarAndLegacyPrompts` →
`clearBankingFixtures` → `SQLIntegrityConstraintViolation` on
`fk_employee_pay_type` (employees still referencing pay_types during
the fixture wipe). It is not in the AP domain and not caused by this
lane (commits here touch only `ApModuleService` + the new portable
test). It is already fixed on `main` by `739da14`
(`worker/fx-fix-banking-paytype-cleanup`), which is not merged into
this lane's base — listed, not fixed, per the lane rule.

## Method

- Live dev battery: `python3 /tmp/fx-probe-bill-detail/battery.py`
  against `http://127.0.0.1:8091` (dev profile, MySQL `errs_db_2`,
  shop 363). No-redirect opener (302 read as 302, never laundered);
  SQL ground truth via `docker exec -i errs-engine-db mariadb`;
  fixtures re-derived at probe time (counts drift between lanes),
  tagged `FXPBD`, cleaned by SQL afterwards — residue verified 0
  (vendors/bills/lines/payments/allocations/journals).
- Portable battery: `PortableApBillLifecycleTest` (repo test) —
  `--spring.profiles.active=portable --experiment` launch, fresh
  in-memory H2 shop, setup + import-skip, CSRF-aware page/API calls,
  SQL ground truth from the app's own DataSource.
- RED→GREEN: the intra-list duplicate probe failed (500) on H2
  before `39ec314` and passes after; verified by running the test
  before and after the fix.
- All test runs through `flock -w 7200 /tmp/errs-tests.lock ./mvnw
  test`.

## COVERAGE

- Live dev battery: 82 probes, 0 fail (run log kept at
  `/tmp/fx-probe-bill-detail/run.log`).
- Portable H2 battery: 1 test, full lifecycle, green.
- Full suite: 843 tests, 0 failures, 1 error — the pre-existing
  banking-lane collision above (fixed on `main`, not in this base).
