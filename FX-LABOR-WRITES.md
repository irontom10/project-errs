# FX-LABOR-WRITES — labor write-path probe report (fx-probe-labor-writes)

- Branch `worker/fx-probe-labor-writes`, cut from main at `6079cbd`
  (merge of fx-probe-accounting-writes).
- Commits: `96de83c` (fix), `9ff6d88` (battery), this report commit.
  Local only — nothing pushed.
- Scope probed: the labor module's entire WRITE surface — labor codes
  (page `POST /labor/codes`, page update `POST /labor/{id}`, API
  `POST /api/v1/labor/codes`, API `PUT /api/v1/labor/codes/{id}`),
  labor track types (page `POST /labor/tracks`), labor prices
  (page `POST /labor/prices`, API `POST /api/v1/labor/prices`) —
  through the defect-class lens F4 (width caps), F7 (FK reference
  existence), F9 (garbage parse), plus duplicate/idempotent state
  guards. The API surface is exactly these mutations + three GETs
  (codes/prices/employees) — verified by controller inventory; the
  GET-only commissions surface has no write route.
- Environment: shared disposable MySQL (docker `errs-engine-db`, port
  33080, `errs_db_2`, shop 363), `@ActiveProfiles("dev")`, test steps
  under `flock -w 7200 /tmp/errs-tests.lock`.
- Fixture hygiene: `labor_codes` is a GLOBAL table (no shop_id) and
  `labor_track_types`/`labor_prices` hang off shop 363 — the
  TestEnv shop-closure helpers do not cover this trio and
  `deleteShopFixtures(363)` would wipe the shared shop, so fixtures
  are tracked by id and deleted id-scoped in `@AfterEach`
  (prices → codes → tracks; the AccountingWriteProbeTest
  ledger-account and LaborCodesGridTest labor-code cleanup patterns).
  Unique `FXL`+nanoTime tokens; rejected writes asserted zero-residue.
  One leak was found and fixed during the lane (two page-create
  probes did not track their planted ids; 4 rows removed
  id-scoped, re-run verified zero `FXL%` residue in
  `labor_codes`/`labor_track_types`).

## Results

| Run | Result |
|---|---|
| Battery, RED (pre-fix) | 21 run, **4 failures** — 3 × `expected:<400> but was:<500>` (the F4 description-TEXT probes), 1 × an inverted assertion in the battery itself (the 409 collision path behaved correctly; the test expected the wrong variable — fixed before the service fix landed) |
| Battery, GREEN (post-fix) | 21 run, 0 failures, 0 errors — re-verified after the fixture-tracking fix with SQL-confirmed zero residue |
| Full suite (under lock) | **948 run, 1 failure, 0 errors, 0 skipped** — the single failure is the documented pre-existing `EngineWorkorderTest.fullLifecycleWithArPosting` (see below); `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind` passed this run |

Counting note: 948 − 21 battery = 927 non-battery tests — exactly the
documented baseline count at `6079cbd` (927 run / 1 pre-existing
failure). Counts taken from `target/surefire-reports/TEST-*.xml`
(battery class 21/0/0 within the suite).

## CONFIRMED & FIXED

One defect class: **F4 — `labor_codes.description` TEXT byte width**
(3 RED probes: API create, API create CJK, page create + page update
share the sink).

Mechanism, verified empirically before the battery was written
(session-scoped TEMPORARY tables under `STRICT_TRANS_TABLES`, zero
pollution):

- `labor_codes.description` is TEXT: 65535 **bytes** under utf8mb4
  (schema identical on both profiles — portable-v1.sql == live MySQL,
  verified 2026-12-18).
- 65536 bytes → `ERROR 1406 (22001) Data too long` →
  `EngineDb.insertReturnKey` throws the raw SQLException →
  `PartService.duplicateOrInvariant` maps everything that is not a
  duplicate to `Invariant("database failure: ...")` → GlobalExceptionHandler
  500 (message replaced with a reference UUID).
- Byte-vs-char isolation probe: 21845 CJK chars + 1 ASCII = 65536
  bytes but only 21846 **characters** — a char-count cap would let it
  through. Confirmed RED with the uncapped service.

**Fix** (once per class, at the shared edge-validation path —
`LaborService.validateCode`, the convergence point of `createCode`
and `updateCode`, `LaborService.java:370`):

- `capText(req.description(), 65535, "description")` — byte-counted,
  mirrors `PurchasingService.capText` (house QA-3/F4 pattern).

Over-width is now a labelled 400 (`"description too long (max 65535
bytes)"`) on all three sinks (API create, page create, page update),
never a 500 and never a silent truncation; rejected writes leave zero
residue (asserted: code counts and row-untouched checks). The
exactly-at-width contract (QA-3) holds: 21845 CJK chars = 65535 bytes
persist and round-trip intact
(`apiDescriptionExactlyAtTextWidthAccepted`).

### Pre-existing guards pinned at the HTTP surface (not re-fixed)

The rest of the write surface was already width/FK-guarded by earlier
sweeps; the battery now pins every guard at HTTP level (they were
never exercised through the controllers before):

- `labor_codes.code` VARCHAR(50) / `title` VARCHAR(200) char caps
  (`validateCode`), `default_hours` / `hourly_rate` via
  `Money.fitWidth(10,3)` / `fitWidth(19,4)`, `labor_track_types`
  track_id/description VARCHAR(50) caps (`addTrack`) — over-width 400
  labelled, exactly-at-width accepted.
- F7 existence guards: `trackOrNull` (code ↔ track, shop-scoped),
  `requireCode` (update target), price-level lookup, API
  laborCodeId null-check — all Validation 400, never an FK-violation
  500. `labor_codes.track_id` has NO database FK (legacy tolerated
  dangling refs; migration-010 added the column without one), so the
  service guard is the only defense — pinned by
  `codeNonexistentTrackIs400` on create, page and API update.
- Live `labor_prices` carries both FKs and the `ck_labor_rate` CHECK
  (SHOW CREATE TABLE verified — identical to portable-v1.sql), so no
  F8 divergence exists on this trio.

## CONFIRMED, NOT FIXED

None. The single confirmed defect class (F4 description TEXT) is
fixed; every other probe passed against existing behavior.

## SUSPECTED

None beyond the pinned current behavior noted in the matrix:

- The page update `POST /labor/{id}` clears `track_id` when the
  `track` param is absent. The real form always submits the select
  (pre-selected via `th:selected` in codeform.html), so this is
  standard form-replace semantics, not data loss; the battery
  documents the param behavior (`pageCreateThenDetailRendersAndPageUpdatePersists`).
- `PUT /api/v1/labor/codes/{id}` nulls `description` when the field
  is omitted — standard full-replacement PUT semantics, pinned by
  `apiCreateUpdateAndSearchCodes`.

## HANDOFF (engine / integrator — outside module scope)

- **`labor_codes` is global (no shop_id)**: a code created through any
  shop's API/page is visible to every shop; `requireCode` on update is
  correspondingly not shop-scoped. This is legacy Autos2000 parity
  (QA-OPS NOTE #4, cited not re-litigated); changing scoping is a
  migration + product decision — forbidden in this lane.
- **`labor_codes.track_id` has no database FK** (migration-010 added
  the column without one): dangling refs are possible via direct SQL
  or import; the service-level existence guard is the only runtime
  defense and is now battery-pinned. Adding the FK is a migration —
  out of domain.
- Mission edge-list mapping note: the mission's "price
  notes/reference" and "commission percent" fields do not exist on
  the real schema — `labor_prices` is exactly
  (labor_code_id, price_level_id, hourly_rate) and commissions is a
  GET-only read surface. Probed the real write surface instead.

Already-covered surface cited, not re-probed: labor READ grids +
sorts on all four read pages (QA-OPS), labor-code service-level width
caps + track assignment (`LaborCodesGridTest`), track/price/employee/
commission grids (`LaborTrackGridTest`, `LaborPricesGridTest`,
`LaborEmployeeGridTest`, `LaborCommissionPageTest`,
`LaborCommissionSummaryTest`), AutosImport labor types
(`AutosImportLaborTypesTest` — import DONE, untouched), error-status
contract (`GlobalExceptionHandler`), fixture-leak contract
(`FixtureHygieneTest`).

## PROBE MATRIX

Statuses: PASS (contract held), DEFECT→FIXED (was 500, now labelled
400). All 21 battery tests green post-fix.

| Route | Probe | Status |
|---|---|---|
| POST /api/v1/labor/codes | happy: create with description/hours/taxable/active, field-exact read-back | PASS |
| 〃 | F4 code > 50 chars → 400 "labor code too long", zero residue | PASS (existing cap, now HTTP-pinned) |
| 〃 | F4 title > 200 chars → 400 "labor title too long" | PASS (existing cap) |
| 〃 | F4 description > 65535 bytes (ASCII) → was 1406→Invariant 500 | DEFECT→FIXED |
| 〃 | F4 description CJK isolation: 21845 CJK + 1 ASCII = 65536 B / 21846 chars | DEFECT→FIXED |
| 〃 | F4 description exactly-at-width (21845 CJK = 65535 B) accepted + round-trips | PASS (QA-3) |
| 〃 | F4 defaultHours `1e20` → 400 "default hours"; negative → 400; `9999999.999` accepted + round-trips | PASS (existing fitWidth) |
| 〃 | F9 garbage hours (`abc`/`NaN`/`12,50`) → 400, zero residue; JSON `NaN` literal malformed → 400; `1e999` → 400 | PASS |
| 〃 | F7 trackId nonexistent → 400 "unknown labor track type", zero residue | PASS |
| 〃 | duplicate code → 409; `{}` / blank code / blank title → 400 labelled; empty body → 400 | PASS |
| PUT /api/v1/labor/codes/{id} | happy: every mutable field incl. description→null, hours 0, flags false | PASS |
| 〃 | F7 nonexistent id → 400 "unknown labor code id"; `/abc` → 404 (no route) | PASS |
| 〃 | F7 nonexistent trackId → 400, row untouched | PASS |
| 〃 | update onto another existing code → 409, original row keeps its own code | PASS |
| POST /labor/codes (page) | happy: create → detail page renders title+description → page update renames, re-hours, param-absent track clears (form pre-selects — see SUSPECTED) | PASS |
| 〃 | F4 code/title over-width → 400 labelled ("labor code too long" / "labor title too long"), zero residue | PASS (existing caps) |
| 〃 | F4 description > 65535 bytes → was 500 | DEFECT→FIXED |
| 〃 | F9 defaultHours `abc` → 400 "invalid number: abc" (`dec()`); blank → accepted NULL | PASS |
| 〃 | F7 track nonexistent → 400 | PASS |
| 〃 | duplicate code → 409; missing required params → 400 (binding is an ErrorResponse) | PASS |
| POST /labor/{id} (page update) | F4 description over-width → was 500; rejected update leaves the row byte-identical | DEFECT→FIXED |
| 〃 | F7 nonexistent id → 400 "unknown labor code id"; long-overflow id (10^20) → 400 type-mismatch; `/labor/abc` → 404 | PASS |
| POST /labor/tracks (page) | happy create; duplicate → 409 (PK shop+track); empty id / blank description → 400 labelled | PASS |
| 〃 | F4 trackId > 50 → 400 "track id too long"; description > 50 → 400 "track description too long"; exactly-at-width 50/50 accepted | PASS (existing caps) |
| POST /labor/prices (page) | happy upsert + identical resubmission stays one row (idempotent) | PASS |
| 〃 | F7 nonexistent laborCodeId → 400; unknown levelCode → 400 | PASS |
| 〃 | F9 rate `abc` / blank → 400; laborCodeId `abc` → 400 type-mismatch; zero residue | PASS |
| POST /api/v1/labor/prices | happy: upsert overwrites the stored rate at the same (code, level), one row, round-trips | PASS |
| 〃 | F4 rate `1e30` / negative → 400 "hourly rate", zero residue | PASS (existing fitWidth) |
| 〃 | F7 laborCodeId 999999999 → 400 labelled; null laborCodeId → 400; unknown levelCode → 400 "price level"; real code unaffected | PASS |
| 〃 | F9 rate `abc`/`NaN`/`12,50` → 400, zero residue | PASS |
| GET /api/v1/labor/{codes,prices,employees} | smoke 200; `page=abc` → 400 type-mismatch | PASS (grids QA-OPS-covered) |
| GET /labor/{id} | existing renders codeform; nonexistent → 404 | PASS (smoke) |

## PRE-EXISTING TEST FAILURES

- `EngineWorkorderTest.fullLifecycleWithArPosting` — documented as
  reproducing on main; failed identically in this run
  (`:106->call:59`, `expected:<200> but was:<409>`). Not chased (per
  mission); unrelated to the labor write surface (this campaign
  touches no workorder code).
- `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind` —
  documented full-suite-context flake (passes alone); **passed** in
  this run.

Suite total this run: **948 run / 1 failure (pre-existing) / 0 errors /
0 skipped**. Green baseline context at `6079cbd`: 927 run / 1
pre-existing failure per the campaign record (927 + 21 battery = 948;
no other test-count drift).