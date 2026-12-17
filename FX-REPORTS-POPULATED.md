# FX-REPORTS-POPULATED — populated report battery (queue item fx-portable-reports-populated)

Agent lane: worker/fx-portable-reports-populated, worktree
/tmp/opencode/wt-fx-portable-reports-populated, branch base `8beb7ba`
(merge of fx-import-coverage-audit). Local commits only; no push.

## MISSION

Launch the portable profile on `--experiment`, seed a representative
dataset through the app's own POST endpoints ONLY, render EVERY report
family on both surfaces (API JSON + HTML page view), SQL
ground-truth every zero-row family before calling anything a defect
(QA-5 precedent: zero rows are not a bug by default), fix only
profile-neutral unambiguous report-SQL defects (RED test first, one
commit per fix), and triage every family.

## RESULT

- **111 families** rendered on both surfaces — all 200, no error
  leaks, no H2 dialect bugs. (Registry count is 111, pinned by
  `ReportRegistryTest`; the "107" in QA-5/DEPLOYMENT.md is stale —
  107 + the round-8 banking lane.)
- **109 families non-zero** on the seeded experiment.
- **2 zero-row families**, both ground-truthed legitimately empty →
  HANDOFF (below).
- **0 report-SQL defects found** → no fix commits, no
  `H2GridSqlCompatTest` extension (no new pinned SQL surface).
- Battery: `src/test/java/net/errs/portable/PortableReportsPopulatedTest.java`
  (commit `14a3e92`), green standalone and inside the full suite.
- Full suite: **829 tests, 0 failures, 1 pre-existing error**
  (`BankingPageTest` — see PRE-EXISTING FAILURES).

## METHOD

`PortableReportsPopulatedTest` launches
`--spring.profiles.active=portable --experiment` with a fresh setup
token, completes setup + import-skip, then seeds exclusively through
page-controller form POSTs (cookie-jar HttpClient + CSRF). Ground
truths run as plain SQL against the same JVM's in-memory H2 through
the context `DataSource`. Every family renders via
`GET /api/v1/reports/{id}` (asserts 200 + `totalCount` shape) and
`GET /reports/view/{id}` (asserts 200, no error view). Every
zero-row family must match a ground-truth case or the test fails.

### Seed inventory (all via app POSTs)

| Entity | Count | Route(s) |
|---|---|---|
| customers | 3 (business fleet, business retail, person) | `POST /customers` |
| customer contacts / address | 3 / 1 | `POST /customers/{id}/contacts`, `/addresses` |
| vendors (active) | 2 | `POST /vendors` (`active=on`) |
| employees | 2 | `POST /employees` |
| labor track / codes / prices | 1 / 2 / 2 | `POST /labor/tracks`, `/labor/codes`, `/labor/prices` |
| part category / parts / prices | 1 / 3 / 2 | `POST /parts/categories`, `/parts/new`, `/parts/{id}/prices` |
| price levels | created | `POST /parts/price-update/setup` |
| vehicles (+ owner links) | 2 | `POST /vehicles` |
| appointments | 2 | `POST /appointments` |
| purchase orders | 2 (1 received 10×, 1 open) | `POST /purchasing`, `/{id}/receive` |
| inventory adjustments | 3 (+5, −1, +5) | `POST /inventory/adjust` |
| canned job + lines | 1 + 2 | `POST /canned`, `/{id}/lines` |
| WO-A | completed→invoiced→closed; 1 warranty labor, 2 part lines, 1 sublet, 1 fee, punch in/out, canned applied, AR payment 50 | wizard + line POSTs, `/complete`, `/status` |
| WO-B | open; 1 labor, punch in | line POSTs |
| estimate → convert → WO-C + revision | 1 + 2 lines + 1 revision | `POST /estimates`, `/lines`, `/convert`, `/workorders/{id}/estimate-revisions` |
| WO-D | soft-deleted | `POST /workorders/{id}/delete` |
| maintenance reminder | 1 active | `POST /reminders/labor` |
| bank account / register txns / drawer day / deposit | 1 / 4 / 1 / 1 | `POST /accounting/banking/...` |
| AP bill (36.00) / payment (20.00, partial) | 1 / 1 | `POST /ap/bills`, `/ap/payments` |
| GL equity account + balanced adjustment | 1 + 1 | `POST /accounting/chart`, `/accounting/adjustments` |
| QB + Peach export marks | 2 | `POST /system/qb-export`, `/system/peach-export` |

## PER-FAMILY TABLE (111 families)

Seeded = rows the seed contributes to the family's source where the
mapping is direct; "derived" = aggregate/join family whose row count
is not a 1:1 seed count. Rendered = measured API `totalCount`.
Verdict: OK / HANDOFF.

| family | seeded | rendered | verdict |
|---|---|---|---|
| ap-detail | 1 bill line | 1 | OK |
| ap-payments | 1 payment | 1 | OK |
| ap-po | 2 POs | 2 | OK |
| ap-purchases | 1 bill | 1 | OK |
| ap-vendor-list | 1 vendor w/ balance (of 2) | 1 | OK |
| ap-vendor-summary | 2 vendors | 2 | OK |
| appointments | 2 | 2 | OK |
| ar-aging-detail | 1 open balance | 1 | OK |
| ar-aging-summary | 1 open balance | 1 | OK |
| ar-cust-recap | 1 customer w/ balance | 1 | OK |
| ar-customer-list | 1 customer w/ balance | 1 | OK |
| ar-statements | 1 | 1 | OK |
| bank-accounts | derived | 2 | OK |
| banking-bank-accounts | 1 account | 1 | OK |
| banking-cash-draw | 1 drawer day | 1 | OK |
| banking-check-register | derived (4 txns seeded) | 5 | OK |
| banking-deposit | derived (1 deposit seeded) | 2 | OK |
| canned-list | 1 | 1 | OK |
| canned-usage | 1 | 1 | OK |
| cash-draw | derived | 3 | OK |
| check-print | 1 AP check | 1 | OK |
| check-register | derived | 1 | OK |
| com-family | derived | 3 | OK |
| comp-labor-wo | 4 WO labor lines | 4 | OK |
| core-usage | unseedable | 0 | HANDOFF |
| cust-history | 3 customers | 3 | OK |
| cust-source | 2 customers w/ source | 2 | OK |
| cust-targeting | 2 customers w/ vehicles | 2 | OK |
| cust-type | 2 typed customers | 2 | OK |
| customer-detail | 3 customers | 3 | OK |
| customer-list | 3 customers | 3 | OK |
| daily-closing | 1 completed WO today | 1 | OK |
| deposit | 1 | 1 | OK |
| email-cust-list | 3 contacts | 3 | OK |
| emp-installed-parts | derived | 4 | OK |
| emp-parts-labor | 2 employees | 2 | OK |
| emp-punches | 2 time entries | 2 | OK |
| emp-summary | 2 employees | 2 | OK |
| finished-jobs | 1 closed WO | 1 | OK |
| gl-balance-sheet | derived (posted GL) | 5 | OK |
| gl-chart-of-accounts | 13 seeded + 1 equity | 14 | OK |
| gl-general-journal | derived (posted GL) | 5 | OK |
| gl-general-ledger | derived (posted GL) | 15 | OK |
| gl-income-statement | derived (posted GL) | 6 | OK |
| gl-preferences | config | 3 | OK |
| gl-sources-of-funds | 1 equity account w/ posted balance | 1 | OK |
| gl-trial-balance | derived (posted GL) | 11 | OK |
| gl-txn-details | derived (posted GL) | 15 | OK |
| gl-txn-display | derived (posted GL) | 15 | OK |
| gl-txn-summary | derived (posted GL) | 11 | OK |
| interface-exports | unseedable | 0 | HANDOFF |
| inventory-complete-list | 3 parts | 3 | OK |
| inventory-nonro | 1 negative adjustment | 1 | OK |
| inventory-onorder | 1 open PO line | 1 | OK |
| inventory-part-history | derived (2 moves for QA-PART-1) | 2 | OK |
| inventory-ro-used | derived | 4 | OK |
| inventory-selector | 3 parts | 3 | OK |
| inventory-single-ro | 1 (filtered part+wo) | 1 | OK |
| inventory-stale | 3 parts (staleDays=-30) | 3 | OK |
| inventory-volume | 3 parts | 3 | OK |
| inventory-worksheet | 3 parts | 3 | OK |
| invoice-summary | 1 invoice | 1 | OK |
| labor-custom-sub | 2 | 2 | OK |
| labor-track-detail | derived | 4 | OK |
| labor-type-list | 2 labor codes | 2 | OK |
| labor-used-detail | derived | 4 | OK |
| mailing-labels | 3 | 3 | OK |
| marketing-help | config | 3 | OK |
| marketing-postcards | 3 | 3 | OK |
| mech-worksheet | 1 | 1 | OK |
| new-cust | 3 customers | 3 | OK |
| non-tax | derived | 3 | OK |
| order-form | 1 | 1 | OK |
| parts-barcode | 3 parts | 3 | OK |
| parts-bti | 3 parts | 3 | OK |
| parts-custom-sub | 1 vendor-linked WO part | 1 | OK |
| parts-list | 3 parts | 3 | OK |
| parts-purchased | 2 PO'd parts | 2 | OK |
| parts-sold-retail | derived | 4 | OK |
| payment-methods-sub | 2 payments (AR+AP) | 2 | OK |
| pl-groups | derived | 4 | OK |
| preferences | config | 1 | OK |
| profit-cust-list | derived (1 profitable WO) | 1 | OK |
| profit-detail | derived | 1 | OK |
| profit-labels-postcards | derived | 1 | OK |
| qe-estimate | 1 estimate | 1 | OK |
| qe-labor-sub | 1 | 1 | OK |
| qe-parts-sub | 1 | 1 | OK |
| renn-worksheet | 3 | 3 | OK |
| report1 | config | 1 | OK |
| ro-totals | derived | 3 | OK |
| sales-totals | 1 | 1 | OK |
| service-writer | 1 | 1 | OK |
| sublet-detail | 1 sublet | 1 | OK |
| tire-depot | 3 | 3 | OK |
| vehicle-custom-sub | 3 | 3 | OK |
| vehicle-history | 3 | 3 | OK |
| vehicle-service-due | 1 reminder | 1 | OK |
| vehicle-targeting | 1 | 1 | OK |
| vendor-list | 2 vendors | 2 | OK |
| warranty | 1 warranty labor line | 1 | OK |
| wo-all-open | 2 open WOs | 2 | OK |
| wo-closed-balance | 1 closed WO | 1 | OK |
| wo-deleted | 1 deleted WO | 1 | OK |
| wo-est-revisions | 1 revision | 1 | OK |
| wo-estimate | 1 converted WO | 1 | OK |
| wo-invoice | 1 invoice | 1 | OK |
| wo-invoice-closed | 1 | 1 | OK |
| wo-invoice-nh | 1 | 1 | OK |
| wo-sublet-family | 1 | 1 | OK |
| work-for-day | 2 time entries | 2 | OK |

`inventory-stale` also renders legitimately empty on its default
365-day window (every movement is today on a fresh experiment) —
ground-truthed in-test; the battery additionally renders it with
`staleDays=-30` to exercise the SQL surface (3 rows).

## CONFIRMED & FIXED

**None.** No profile-neutral unambiguous report-SQL defect was found.
Three zero-row candidates surfaced during the sweep and all three
were seed-side, not report SQL:

1. **ap-vendor-list / ap-vendor-summary** — zero because the seeded
   vendors were inactive: the vendor form treats an absent `active`
   field as inactive (`VendorService.activeFlag`), and both reports
   filter `v.active = TRUE`. Fixed in the seed (`active=on`), not in
   SQL.
2. **gl-sources-of-funds** — zero because the seeded chart of
   accounts carries no equity rows (`portable-v1.sql` seeds
   asset/liability/revenue/expense only) and the family reads posted
   equity balances; WO completions post revenue/expense only. Fixed
   in the seed (equity account via `POST /accounting/chart` +
   balanced adjustment via `POST /accounting/adjustments`), not in
   SQL.

No fix commits were therefore made, and no new pinned SQL surface
was introduced (`H2GridSqlCompatTest` needs no extension). The
defect-class reference mentioned in the queue item was not located in
the repo (`docs/` carries `errs-report-workspace.md` and
`shared-list-grid.md`); moot, since no fixes were committed.

## HANDOFF

1. **core-usage** — legitimately empty and unseedable through any
   app POST path: `work_order_parts.core_charge` is written only by
   the single INSERT in `WorkOrderService.addPart`, and all four call
   sites (page controller, API controller, canned-job copy, estimate
   conversion) pass a null core charge; the parts catalog INSERT does
   not set `parts.core_charge` either, and no POST path updates it.
   Exposing core charge on the part/WO line write paths is a
   product decision — out of this lane's scope.
2. **interface-exports** — legitimately empty on a fresh experiment:
   its source `external_record_links` is written only by
   AutosImport/AutosAccountingImport (forbidden to this lane); the QB
   and Peach interchange exports write `export_marks`, not record
   links. Feeding the family requires the import lane.

## PRE-EXISTING FAILURES

- `net.errs.internal.banking.BankingPageTest.emptyStatesRenderWithStatusbarAndLegacyPrompts`
  — 1 error in the
  829-test suite. Root cause: `clearBankingFixtures` deletes
  `pay_types WHERE shop_id = 363` in dev MySQL `errs_db_2`, but the
  imported HIST employees (E1–E13) carry `pay_type_id` values
  referencing those rows; FK `fk_employee_pay_type` (migration 0024,
  employee-parity lane) blocks the delete. **Verified identical
  failure at base commit `8beb7ba`** (temporary worktree run), so it
  predates this lane. Unrelated: this lane adds only a portable
  H2 battery; the failing test runs against the shared dev MySQL.
  Not fixable within this lane's allowed paths
  (`src/test/java/net/errs/portable/**` + `src/main` report-SQL
  hunks only).

Known transient `EngineJournalTest.concurrentPostersNeverCollideOnEntryNumber`
did not occur in this run.

## COMMITS

- `14a3e92` test(portable): populated report battery — seed via app
  POSTs, render all 111 families on API+page, SQL ground-truth the
  two legitimate empties (fx-portable-reports-populated)
- (final) docs: FX-REPORTS-POPULATED report (this file)

Suite verdict: 829 tests, 0 failures, 1 pre-existing error
(BankingPageTest, reproduced at base). Battery green standalone and
in-suite. Lane stops here.