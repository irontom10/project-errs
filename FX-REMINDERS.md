# FX-REMINDERS — QA probe: reminders module

Lane: `worker/fx-probe-reminders` · Queue item: fx-probe-reminders ·
Date: 2026-12-17 · Domain: the reminders module — `ReminderService`,
`ReminderPageController` (8 routes), `ReminderApiController` (4 routes),
the five `internal/pages/reminders/` templates, the WO
labor-reminders pane (read-side consumer), and the reminder tests.

## Headline

**Three confirmed defects, all fixed** (one cross-shop data defect that
corrupted a foreign plan and 400'd generation, one CONVENTIONS §1
skeleton drop, one F7 guard pair), each landing RED-test-first with the
canonical fix in one commit. The live dev battery (21 probes) is green
21/21 post-fix — W6 was the sole failure pre-fix — and the portable H2
battery is green 1/1 (LAST_INSERT_ID generated keys, NOW(6) stamping and
the shop-scoped plan lookup all proven on H2). Full suite: 846 tests,
2 failures, 0 errors — both failures pre-existing/contextual, proven at
the merge base (2d6c2a6 full suite: 842 tests, 2 failures, 0 errors,
the same BankingReportsTest failure plus a *different* second class).
One SUSPECTED (report-only, parity-shaped, no RED path), five HANDOFF
items. Zero unresolved reminders-domain defects.

## Surfaces enumerated

- `net.errs.internal.reminders.ReminderService` — the module's only
  service: grid reads (maintenance reminders + internal notes), the
  plan list, instance `create`, `markSent`, `createLaborReminders`
  generation, and the shared SQL (`planNameLookupSql`,
  `lastOdometerSql` — H2-proven via `H2GridSqlCompatTest`).
- `ReminderPageController` — 8 routes: GET `/reminders` (status
  filter), GET `/reminders/new` (customer search + vehicle stage), POST
  `/reminders` (create), GET `/reminders/labor` (picker), POST
  `/reminders/labor` (generate), GET `/reminders/{id}` (detail), POST
  `/reminders/{id}/sent` (mark-sent), GET `/reminders/internal`.
- `ReminderApiController` — `/api/v1/reminders` family: list (paged +
  filtered), `/plans`, `/internal`, POST `/{id}/sent` (no body).
- Templates: `internal/pages/reminders/{index,new,labor,detail,internal}.html`
  plus the consumer pane `workorder/labor-reminders.html` (due-window
  filter, read-side).
- Data model: `maintenance_plans` (shop-scoped; the plan name binds the
  labor code, reused across runs), `maintenance_reminders` (per-vehicle
  instances, legacy tblRemindersSet rows), `internal_reminders`
  (employee notes — READ-ONLY inside the module; the write surface is
  the Autos import, `AutosImportInternalRemindersTest`, out of domain).
- Consumers (out of domain, smoke only): WO detail labor-reminders
  pane; nav "Reminders" entries.

## Surfaces probed (verdicts)

Live dev battery — port 8094 (worktree-built instance, dev profile,
shop 363, shared `errs_db_2`), 21 probes, every write SQL-backed
(`docker exec -i errs-engine-db mariadb`), fixtures TAG'd and
self-cleaned (residue verified zero, R13). Pre-fix score 20/21 with W6
the sole real failure; post-fix 21/21.

Reads:

| # | Surface | Probe | Verdict |
|---|---------|-------|---------|
| R1 | GET /reminders baseline | status=200, rows=9, sql=9 | PASS |
| R2 | status filter | active=9/9, done-empty, invalid=400 | PASS |
| R3 | sorts (due asc/desc, dueMileage, invalid) | 200,200,200,400,400 | PASS |
| R4 | column filters + negative control + edges | neg=0, hit=1/1, badDate/invRange/badNum/numInv=400 | PASS |
| R5 | pagination ceil parity + clamp | pages=3/3, p2=200, clamp=200 | PASS |
| R6 | hostile inputs (`' OR 1=1--`, `<script>`, `%`, `!`, `_`) | all 200, no 500 | PASS |
| R7 | GET /reminders/new search | search=200, neg=0, hit=1 | PASS |
| R8 | vehicle stage lists customer vehicles | 200 | PASS |
| R9 | detail + missing/non-numeric id | 200 / 404 / 404 | PASS |
| R10 | GET /reminders/labor + search + form stage | 200,200,200, neg=0 | PASS |
| R11 | internal grid baseline/filter/negative/edges | rows=6/6, neg=0, badDate=400, sort=200 | PASS |
| R12 | API reads (list/plans/internal) | list=9/9, done=0, plans=9, internal=6/6 | PASS |
| R13 | fixture residue + internal untouched | residue=0, ir=6 | PASS |

Writes:

| # | Surface | Probe | Verdict |
|---|---------|-------|---------|
| W1 | POST /reminders happy path | 302 → detail, row active with due date/num | PASS |
| W2 | create edges (missing plan / bad refs / garbage date+num) | 400 class, no 500 | PASS |
| W3 | mark-sent happy / already-sent / missing / cross-shop | 302+done+stamp / idempotent 302 / 404 / cross-shop 404 stays active | PASS |
| W4 | POST /reminders/labor generates plan+instance | 302, plan [30d/100mi/active/shop], instance due=+30d, mileage=odo+miles | PASS |
| W5 | labor edges (no days/miles, bad code, bad customer, garbage days) | 400,400,400,400 | PASS |
| W6 | cross-shop same-name plan lookup isolation | **pre-fix FAIL** (foreign plan reused+updated, 400) → **post-fix PASS**: 302, foreign plan untouched (15d), own plan created, instance bound to own plan | FIXED |
| W7 | WO labor-reminders pane + Due Between edges | base=200, badDate/invRange=400, valid=200, missing=404 | PASS |
| W8 | API send JSON / form POST / missing | json=200 `{"ok":true}`, form=200 (route takes no body — see HANDOFF 5), missing=404 | PASS |

Portable battery (`PortableRemindersTest`, 1/1 green) — `--experiment`
in-memory H2 via the test harness (EngineOnboardingTest/PortableVehiclesTest
pattern: setup token, CSRF, app-POST seeding): setup + import-skip;
fixtures through app surfaces (customer, vehicle, labor code); empty
reads on H2; labor generation (plan INSERT via generated keys, per-vehicle
instances, due-date and last-odometer+miles math); grid reads with
shop-scoped filters, negative controls, sort/edge 400s; detail +
mark-sent ladder (NOW(6) stamp, resend idempotency, 404); create ladder
(F7/F9 edges: missing plan, unknown vehicle, garbage date); labor edges
(no days/miles, unknown code, garbage days) + same-shop plan reuse on
rerun (one plan, Run=No deactivates it); internal empty state; API send
family (JSON ok, 404, sent leaves the active view). Portable is
single-shop, so the cross-shop isolation (W6) is probed on dev instead.

Unit classes: `LaborReminderCreateTest` 5/5 (3 pre-existing + W6 +
2 F7 RED tests), `RemindersGridTest` 3/3, `InternalRemindersGridTest`
2/2, `H2GridSqlCompatTest` 14/14 (labor SQL re-shaped for the
two-shop lookup), `TemplateSkeletonTest` 1/1 (+/reminders/labor URL),
`PortableRemindersTest` 1/1.

## Edge-class coverage (canonical reference)

- **F4 width**: form-vs-schema widths probed via the invRange/badNum/
  numInv edge class (R4, W2, W5) — garbage/overflow lands in the 400
  Validation class, never a 500. Holds on both profiles.
- **F7 requireRef**: existence-only guards. `create()`'s vehicle check
  and the labor generation's customer check carried `deleted_at IS NULL`
  filters — FIXED (commit `1773f7d`): soft-deleted references stay
  valid (stale forms, API callers), the canonical requireRef shape.
  The generation vehicle *list* filter (`a.deleted_at IS NULL`) is
  scope, not an FK guard — kept deliberately (generating reminders for
  soft-deleted vehicles would be odd; legacy-shaped).
- **F8 raw-vs-typed bind**: the shared SQL executes on H2 MODE=MySQL
  (`H2GridSqlCompatTest` 14/14, portable battery green); live filters
  are ci-collation-aware and probed with hostile + wildcard inputs (R6).
- **F9 parse**: `num()`/`date()` Validation edges — badDate, invRange,
  badNum, numInv, garbage days/dates all 400 (R4, W2, W5, W7).

## CONFIRMED & FIXED

1. **`0c6ab06` — cross-shop plan-name lookup (W6).** `planNameLookupSql()`
   had no `shop_id` filter while `create()`'s plan check enforces it:
   regenerating a labor reminder whose plan name collided with a
   foreign shop's plan found the lower-id foreign row (shop 999999),
   UPDATEd its interval 15→45 days, then 400'd this shop's generation
   via the plan's shop check — foreign-row corruption plus broken
   generation, unambiguous and profile-neutral. Fix: bind the shop id
   into the lookup (single caller, shared SQL). RED:
   `laborReminderPlanLookupIsShopScoped` (foreign plan planted below
   the insert range so the unscoped `ORDER BY id` picks it first —
   failed 400-red, green after). H2 twin re-shaped in
   `H2GridSqlCompatTest` (two same-named plans, foreign carries the
   lower id). Live post-fix: foreign stays 15d, own plan created,
   302, instance bound to own plan.
2. **`8c454ea` — CONVENTIONS §1 statusbar on `/reminders/labor`.** The
   frmCRLaborSel picker was the one reminders page dropping the
   skeleton fragment (all five siblings carried it). RED:
   `TemplateSkeletonTest.pagesCarryTheStatusbar` + the URL.
3. **`1773f7d` — F7 existence-only guards.** `create()`'s vehicle check
   and `createLaborReminders`' customer check dropped `deleted_at IS
   NULL` (canonical requireRef: existence only, labelled 400 on a
   miss). RED: `createAcceptsSoftDeletedVehicleReference` +
   `laborGenerationAcceptsSoftDeletedCustomerReference` (both 400-red
   → green: soft-deleted refs keep working).

## CONFIRMED-NOT-FIXED

- **markSent idempotency** (already-sent → 302, stamp unchanged):
  CONVENTIONS §4 "duplicate submissions are idempotent" — intentional.
  Verified live (W3) and portable. Not a defect.
- No other in-domain product-shape issues surfaced. The parity-matrix
  "partial" entries are kb-side staleness, not ERRS gaps (HANDOFF 4).

## SUSPECTED (report-only, no fix this lane)

- **`createLaborReminders` is not atomic across connections**: the plan
  INSERT/UPDATE commits on the first connection, then each vehicle's
  instance is created via `create()` on separate connections — a
  mid-generation failure would leave the plan mutated with a partial
  instance set. Not fixed because: (a) no failure-injection path yields
  a RED test without touching shared infra; (b) legacy frmCRCreateLabor
  committed per row — the shape is parity-correct; (c) all inputs are
  pre-validated before the first write, so the window is narrow.
  Product-shape call for Jesse.

## HANDOFF (product decisions + out-of-domain)

1. **BankingReportsTest date-rollover failure** (banking lane; see
   PRE-EXISTING). Mechanism proven, fix direction: derive both sides of
   the day-bucket comparison from one clock source (JVM wall clock per
   DEPLOYMENT.md §3, or DB clock) instead of mixing the UTC-session
   `NOW()` with the LOCAL-session `CURDATE()`.
2. **Shared-DB suite-context instability** (test-infra lane): the second
   full-suite failure swaps between runs — HEAD:
   `EngineReportsArMktFixTest.custSourceDocumentsUnmigratedSourceGap`
   ("cust source rows expected 2 got 0"), BASE: `EngineJournalTest`.
   ARMK is green class-alone at HEAD. Its fixtures rename the SHARED
   TestEnv customer per run (`UPDATE customers SET company_name =
   'TEST ARME-ENV <suffix>'`) and ambient rows accumulate across runs —
   a collision-prone pattern. Not lane-caused (this lane's diff is
   reminders-only; neither failing class loads the reminders path).
3. **Statusbar-less pages** (triage): 15 templates carry no statusbar
   replace — the five banking print pages, estimate print, home login,
   three report print pages, system import/setup/status, workorder
   estimate/invoice. The print/login/system chrome may be deliberate;
   `/reminders/labor` (fixed here) was the one a2k list/picker page.
   Jesse's call whether the rest are intentional.
4. **Stale parity-matrix entries** (kb-side): `15-parity-matrix.md`
   marks frmCRCreateLabor "partial — not implemented in ERRS (tblCRLabor
   0 rows, dormant)" but `/reminders/labor` generation is implemented and
   probed live (W4–W6); frmCRList/frmCRView family entries predate the
   ListGrid port. kb update, not ERRS.
5. **W8 artifact note** (harness, not app): form-encoded POST to
   `/api/v1/reminders/{id}/sent` returns 200 — the route takes no body,
   so the JSON-415 contract note does not apply to it. Recorded so
   later batteries don't re-chase it.

## Legacy parity map

Corpus anchors (`~/git/autos2000/kb/corpus/Autos2000-mde-str16.txt`)
grepped against the module; every anchor has an ERRS surface:

| Legacy form | ERRS surface | Verdict |
|---|---|---|
| frmInternalReminders | GET /reminders/internal + API /internal | verified (R11/R12; InternalRemindersGridTest) |
| frmOrderReminder | /reminders family | verified (matrix: reminders-e2e.js 14/14) |
| frmCRCreate | /reminders/new ladder | verified (matrix: reminders-create-e2e.js 10/10; R7/W1/W2) |
| frmCRCreateLabor | /reminders/labor generate | verified live (W4–W6); matrix entry stale → HANDOFF 4 |
| frmCRLabor / frmCRLaborSel / frmCRLaborSub | picker + form stage | verified (R10, W5; statusbar fix) |
| frmCRList / frmCRListSub / frmCRView / frmCRViewSub | grid + detail | verified (R1–R6, R9) |
| frmCRCustomerView | customer-scoped views | verified (matrix 14/14; R7/R8) |
| frmWOLaborReminder(s) | WO pane | verified (W7) |

No gaps found: every corpus `frm*` anchor maps to a probed surface.

## PRE-EXISTING FAILURES

Full suite at HEAD: **846 tests, 2 failures, 0 errors**. Full suite at
merge base 2d6c2a6 (fresh worktree, same night, same shared DB):
**842 tests, 2 failures, 0 errors** — `BankingReportsTest` (same
failure) plus `EngineJournalTest` (a *different* second class). Both
failures are outside the reminders domain:

- **`BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`**
  ("planted Cash tender is inside the bucket") — deterministic: fails
  class-alone at HEAD *and* at base. Mechanism: UTC midnight rollover.
  The DB container session is UTC (`NOW()` = 2026-12-18 00:11 vs host
  19:11 EST) while the JDBC URL forces `connectionTimeZone=LOCAL`
  (EST). SQL proof: the day bucket for DB-today 2026-12-18 sums 0.00
  (the planted 10.00 excluded by the date split) while 2026-12-17 sums
  1500.00. The banking lane was green when it committed at 18:14 EST
  (23:14 UTC — pre-rollover); both red runs are post-00:00 UTC.
  Out of domain (banking test infra — forbidden here). Direction in
  HANDOFF 1.
- **The second failure is contextual, not deterministic**: HEAD full
  suite fails `EngineReportsArMktFixTest.custSourceDocumentsUnmigrated-
  SourceGap` (green class-alone at HEAD, twice in-suite); base full
  suite fails `EngineJournalTest` instead. Ambient-state/order
  dependent on the shared disposable DB (HANDOFF 2). The banking
  lane's "842 with 0 errors" was a point-in-time observation; the
  suite context is no longer deterministically green at base either.

## Method

- **Instance topology**: dedicated port-8094 instance launched from this
  worktree (`mvnw spring-boot:run`, dev profile, shared `errs_db_2`,
  shop 363). The shared 8090/8091 instances serve the main checkout's
  uncommitted WIP — attribution requires worktree-built code. spring-
  boot-devtools reloaded the recompiled classes per fix batch; the
  post-fix live re-probe (W6 green, foreign plan untouched) is direct
  evidence the served code carried the fix.
- **Probe mechanics** (`/tmp/fx-reminders/probe.py`): no-redirect
  opener (every 302 read as 302, never laundered to 200); cell
  extraction reads `<input value>` / `<option selected>` attrs (QA-2
  rule); negative controls (`zzznomatch` → 0 rows) on every
  filter/search surface; SQL-backed exact counts via
  `docker exec -i errs-engine-db mariadb` (session-scoped `@vars`
  re-SELECTed within one session — docker exec sessions do not persist);
  ci-collation-aware LIKE fragments; hostile inputs on every filter;
  fixtures TAG'd `FXR<timestamp>` with finally-cleanup and residue
  verified zero (R13); the WO pane probed on work_order 20832.
- **Portable profile**: probed via the test harness (`--experiment`,
  in-memory H2, EngineOnboardingTest helper pattern), not a live
  instance — portable is disposable-per-launch by design (PORTABLE.md).
- **Tests**: `flock -w 7200 /tmp/errs-tests.lock ./mvnw test` (mvn not
  on PATH); fixtures in-test, deleted in finally. Discrimination
  protocol for full-suite failures: class-alone rerun → merge-base
  worktree run → list in this report.

## COVERAGE

- Suite delta **+4 test methods** (842 → 846):
  `laborReminderPlanLookupIsShopScoped`,
  `createAcceptsSoftDeletedVehicleReference`,
  `laborGenerationAcceptsSoftDeletedCustomerReference`
  (LaborReminderCreateTest 3→5), `PortableRemindersTest` (new, 1).
  `TemplateSkeletonTest` extended (+1 URL, same count);
  `H2GridSqlCompatTest.laborReminderSqlExecutesOnH2` re-shaped for the
  two-shop lookup (same count).
- Class states post-lane: LaborReminderCreateTest 5/5, RemindersGridTest
  3/3, InternalRemindersGridTest 2/2, H2GridSqlCompatTest 14/14,
  TemplateSkeletonTest 1/1, PortableRemindersTest 1/1.
- Commits (this lane, in order): `0c6ab06` (fix: shop-scoped lookup),
  `8c454ea` (fix: statusbar), `4b21902` (test: portable battery),
  `1773f7d` (fix: F7 guards), + this report (final commit).
