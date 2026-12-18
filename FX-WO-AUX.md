# FX-WO-AUX — QA probe: WO auxiliary surfaces (fx-probe-wo-aux-surfaces)

Battery: `src/test/java/net/errs/internal/workorder/WoAuxSurfacesProbeTest`
(17 tests, MockMvc @ActiveProfiles("dev"), shared disposable MySQL shop
363, TestEnv-scoped fixtures, commit dd0d049). Worktree clean at
6079cbd; no shared-tree WIP copied in.

Headline: **the WO-adjacent writable cluster holds the edge contract.**
Zero in-domain defects — no fix commits. One confirmed customer-domain
defect (OC `notes` TEXT width) goes to HANDOFF. One suspected finding
(out-of-dropdown type/source values, no FK by schema design). Full
suite under the lock: **944 run / 1 failure / 0 errors** (baseline 927
+ 17 new; the failure is the documented pre-existing
EngineWorkorderTest.fullLifecycleWithArPosting).

Method notes: the round-8 parity tests (WorkOrderStandardRecommendations
Test, WorkOrderOcCustomerTest, WorkOrderRoutingTest) already pin the
happy wiring; this battery does not re-probe CustomerService as a
battery (QA-7 owns it) — it probes the OC page wiring, the dropdown
contracts, the redirects, and the four edge classes (F4/F7/F8/F9) on
every writable surface. All probes assert 400 Validation with a
labelled message (never 500 Invariant/IllegalArgument, never silent
truncation) except the one pinned defect, which asserts the observed
500 shape until the owner fixes it.

## CONFIRMED & FIXED

None. Every in-domain writable surface (StandardRecommendationsController
CRUD, WorkOrderPageController tickets/splash/OC routes) returned the
owed 400/404/302 contracts on first run — no RED-to-fix cycle was
needed. The battery's only red run was two test-code bugs (invoice
fixture used status 'open' against ck_invoice_status — the constraint
allows draft/issued/paid/void — and the over-width CJK probe used 26
chars instead of 51); both fixed inside the test class, product code
untouched.

Width semantics verified (F4): `standard_recommendations.rec_title`
varchar(50) / `rec_detail` varchar(255) count CHARACTERS (utf8mb4
4-byte-per-char is the row-budget limit, not the column width), so
the service's character-count `require()` caps are the correct
template here — unlike the TEXT-byte case (PurchasingService.capText)
the accounting/purchasing lanes needed. Exactly-at-width multi-byte
text (25 CJK + 25 ASCII = 50 chars) stores intact; 51 chars 400s.
The OC form's VARCHAR widths (company 200, names 100, taxRef 100,
type 40, source 64) all 400 at width+1 with labelled messages
(QA-7 caps holding through the OC wiring).

## CONFIRMED, NOT FIXED

- **OC `notes` over the TEXT width → 500 Invariant** (customer domain,
  see HANDOFF). `customers.notes` is TEXT (65535 BYTES); CustomerService
  create/update cap every VARCHAR width (QA-7/F4) but never cap the two
  TEXT columns (`notes`, `internal_comments` — the OC form submits
  notes; internal_comments is not on the OC form). A 65536-byte note
  reaches MySQL strict mode as a raw 1406 truncation →
  `Invariant("customer insert failed")` → 500. Pinned as the observed
  shape in `ocFormNotesBeyondTheTextWidthSurfaceTheCustomerDomainGap`
  so the battery stays green and the defect stays visible.

## SUSPECTED

- **Out-of-dropdown type/source values persist** (informational, no
  fix proposed). `customerType`/`customerSource` are bare VARCHARs
  with no FK to a reference table — the legacy tblCustomerTypes
  (4 rows) / tblSourceofCustomer (5 rows) lists are UI dropdowns only,
  mirrored in WorkOrderPageController.OC_CUSTOMER_TYPES/SOURCES. A
  POST with `customerType=Bogus Type` persists intact
  (`ocTypeSourceOutsideTheDropdownListsAreAcceptedByDesign`). Same
  shape as the QA-3 vehicle-engine orphan-make finding ("no FK by
  schema design") — product decision whether the server should
  whitelist; left out per report-only policy.

## HANDOFF (addressed to the integrator)

1. **CustomerService TEXT caps (F4 remainder)** — `notes` and
   `internal_comments` are the only customer-domain columns without a
   width cap; both are TEXT (65535 bytes). Reachable from the OC
   customer form (textarea has no maxlength) and the customer detail
   page. Fix template already merged twice: PurchasingService.capText
   (UTF-8 byte count — TEXT counts BYTES, not characters) from the
   purchasing/inventory round; cap() at schema width stays for the
   VARCHARs. Expected shape: 400 Validation
   "notes too long (max 65535 bytes)" at width+1. Out of this lane's
   domain (customer package), so report-only.
2. **EngineWorkorderTest.fullLifecycleWithArPosting** — the documented
   pre-existing full-suite failure (409 vs 200 at :106), untouched,
   listed per protocol.

## PROBE MATRIX

Every writable route + tab/filter parameter probed. PASS = contract
held on first run; DEFECT→HANDOFF = confirmed defect outside domain.

| # | Route / param | Probe | Verdict |
|---|---------------|-------|---------|
| 1 | GET /workorders/standard-recommendations | list renders datasheet chrome | PASS |
| 2 | GET …?q= (filter) | q narrows by title/detail; `%`/`_` stay escaped literals; no-match → empty state | PASS |
| 3 | POST …/standard-recommendations (create) | happy: 302 → library, row listed | PASS |
| 4 | POST … (create) F4 | title 51 / detail 256 chars → 400 "too long"; blank/missing → 400 labelled | PASS |
| 5 | POST … (create) F4 | exactly-at-width 50-char CJK+ASCII title / 255-char detail accepted, stored untruncated; 51 chars → 400 | PASS |
| 6 | POST …/{id} (update) | happy: 302, detail replaced | PASS |
| 7 | POST …/{id} F7 | unknown id → 404 NotFound | PASS |
| 8 | POST …/{id} F8-family | garbage id (`abc`) → 400 "Invalid value for 'id'" | PASS |
| 9 | POST …/{id}/delete | happy: 302, row gone | PASS |
| 10 | POST …/{id}/delete F7 | unknown id → 404 NotFound | PASS |
| 11 | GET /workorders/splash | module splash renders (shop name, title) | PASS |
| 12 | GET /workorders (default) | open-WO window, no tabs, editable statuses only (routing parity) | PASS |
| 13 | GET /workorders?tab=counter | legacy redirect → /workorders/tickets?tab=counter | PASS |
| 14 | GET /workorders?tab=estimates | legacy redirect → /workorders/tickets?tab=estimates | PASS |
| 15 | GET /workorders/tickets?tab=estimates | handoff redirect → /estimates | PASS |
| 16 | GET /workorders/tickets (default) | tabbed window, tab=workorders model | PASS |
| 17 | GET /workorders/tickets?tab=counter | OC customer (via OC form) → OC WO + issued unpaid invoice fixture → row renders (WO #, company); edit dialog prefills; POST update persists Retail/Walk-In → 302 counter | PASS |
| 18 | GET …tickets?tab=bogus | 400 "Unknown ticket tab" (both /workorders and /workorders/tickets) | PASS |
| 19 | …tickets page/size (F8 typed binding) | `page=abc`, `size=1.5` → 400 "Invalid value for 'page'/'size'"; `page=0`, `size=-4`, `page=99999`, `size=100000` clamp → 200 (QA-OPS clamp contract) | PASS |
| 20 | …tickets q | `' OR 1=1--` → 200 escaped; `<script>` payload not reflected raw | PASS |
| 21 | …tickets sort | `sort=bogus` → 400 "Invalid list sort"; `sort=number:asc` → 200 | PASS |
| 22 | …tickets column filters (F9) | `f_completedMin=yesterday` → 400 "Date Completed: invalid date"; min>max → 400 "start exceeds end"; `f_receivedMin=nope` → 400 "Received: …" | PASS |
| 23 | GET /workorders/oc/customers/new | Add OC Customer renders; legacy dropdown contracts: 4 types (Charge Account/Commercial/Retail/Wholesale), 5 sources (Newspaper Flyer/Catalog/Magazine/Referral/Walk-In), (none) option, kind select | PASS |
| 24 | POST /workorders/oc/customers (create) | happy: 302 → /workorders/tickets?tab=counter; customer_type/customer_source persist | PASS |
| 25 | POST … F4 | company 201 / firstName 101 / taxRef 101 / type 41 / source 65 → 400 labelled "too long" | PASS |
| 26 | POST … F4 | notes 65536 bytes → **500 Invariant** (TEXT uncapped) — customer domain | DEFECT→HANDOFF |
| 27 | POST … F9 | customerSince garbage → 400 "customerSince…"; creditLimit `12ab` → 400 "credit limit must be numeric"; kind `corporation` → 400; business w/o company → 400; person w/o name → 400 | PASS |
| 28 | POST … dropdown contract | type/source outside the legacy lists persist (no FK by design) | SUSPECTED |
| 29 | GET /workorders/oc/customers/{id} | happy: Edit OC Customer prefills type/source selected + posts to the OC edit route | PASS |
| 30 | GET …/{id} F7 / F8 | unknown id → 404 NotFound; `abc` → 400 "Invalid value for 'id'" | PASS |
| 31 | POST /workorders/oc/customers/{id} (update) | happy: 302 → counter tab, type/source updated | PASS |
| 32 | POST …/{id} F7 / F8 | unknown id → 404 NotFound; `abc` → 400 Validation | PASS |
| 33 | F9 on std-rec form | N/A — no date/number fields on frmStrdRec parity form | N/A |

Fixture hygiene: every probe plants TEST/FX-prefixed tokens in shop 363
(ids recorded in-test); cleanup via `TestEnv.deleteCustomerFixtures`
(customer-scoped closure incl. the planted WO/invoice) plus id-scoped
DELETEs for the recommendation rows. No name-sweeps; TestEnv.java
untouched.

## PRE-EXISTING TEST FAILURES

- `EngineWorkorderTest.fullLifecycleWithArPosting` — 409 vs 200 at
  :106 (documented baseline failure at 6079cbd; engine domain, not
  chased).
- `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind` — known
  full-suite-context flake (passes alone); did NOT fail in this run.
- Full suite under the lock: 944 run / 1 failure / 0 errors (= merged
  baseline 927/1/0 + 17 new probes, all green).

## COMMITS

- dd0d049 test(workorder): WoAuxSurfacesProbeTest — 17-probe WO
  aux-surface battery (fx-probe-wo-aux-surfaces)
- (report commit — FX-WO-AUX.md, final)
