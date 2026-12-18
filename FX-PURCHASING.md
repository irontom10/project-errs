# FX-PURCHASING — purchasing + inventory WRITE paths (F4/F7/F9 sweep)

Queue item: `fx-probe-purchasing-inventory-writes`. Branch
`worker/fx-probe-purchasing-inventory-writes`, base `eb78073`. Fix commits:
`d810db8` (F4 purchasing widths), `2ebd0d4` (F9 strict dates), `5d8f565`
(F4 inventory reason), `71c4e2b` (TEXT caps count UTF-8 bytes). Date:
2026-12-18.

Scope: QA-OPS covered the purchasing/inventory READ paths; this lane probes
every WRITE route (purchasing create/lines/delete/calculate/notes/receive/
close on both the page and `/api/v1` surfaces; `/inventory/adjust` and
`/api/v1/inventory/adjustments`) against the shared disposable DB (shop 363,
MockMvc, fixtures planted in-test with TEST-prefixed tokens and deleted in
`@AfterEach`). Contract per defect-classes.md: bad input is a labelled
`Validation` (HTTP 400) — never Invariant/IllegalArgument 500, never silent
truncation or misparse; state violations stay State/Duplicate (409); missing
entities stay NotFound (404).

## CONFIRMED & FIXED

**F4-1 — purchasing write widths reach the database uncapped (d810db8).**
`purchase_orders.purchase_order_number` VARCHAR(80),
`purchase_order_lines.description` VARCHAR(500), `notes` TEXT and
`quantity_ordered` DECIMAL(18,4) / `unit_cost` DECIMAL(19,4) had no edge
guards: 81-char PO numbers, 501-char descriptions, 16-integer-digit
quantities and 21-digit costs hit MariaDB strict mode (1406/1264) and
surfaced as `Invariant` 500 (proven: direct service-layer call —
`Data too long for column 'purchase_order_number'`). Fix, once per class in
`PurchasingService`: house `cap()` (char-count, VARCHAR fields) plus
`Money.fitWidth` (HALF_UP scale rounding matching MariaDB's insert-time
rounding, then integer-digit rejection) on quantity/unitCost, applied in
`create`, `normalizeLine` (shared by create + addLine) and `updateNotes`.
Exactly-at-width stays accepted and stored in full (QA-3 contract): 80-char
PO number and 500-char description pinned via stored-value assertions.

**F9 — lenient expectedAt parse: silent rollover and out-of-range 500
(2ebd0d4).** `java.sql.Date.valueOf` was empirically probed
(scratch DateProbe, JDK 21): `"2026-02-30"` silently rolls over to
2026-03-02 (misparsed storage — contract violation), `"2026-2-3"` is
accepted leniently, and `"0001-01-01"` parses in Java but sits below the
MariaDB DATETIME minimum (1000-01-01) → error 1292 → Invariant 500. Fix:
strict `LocalDate.parse` (ISO only) plus a range check
1000-01-01..9999-12-31 in `PurchasingService.date()` — labelled 400s for
garbage, rollover and out-of-range dates. Page forms use `type="date"`
(ISO), so the happy path is unaffected (pinned).

**F4-2 — inventory adjustment reason uncapped into notes TEXT (5d8f565,
refined by 71c4e2b).** `InventoryService.adjust` already guarded the delta
width (`Money.fitWidth(18,4)`) but the reason went straight into
`inventory_movements.notes` TEXT: 65536 chars → 1406 → the engine wraps the
SQLException as `Invariant` → 500. Fix: `NOTES_MAX = 65535` cap with a
labelled 400. Refinement proven by probe: TEXT counts BYTES (utf8mb4), not
characters — a char-count cap still let 21846 CJK chars (65538 bytes)
reach the DB as a 500. Both TEXT caps (purchasing notes, inventory reason)
now count UTF-8 bytes: 21845 CJK chars (65535 bytes) accepted, one more
rejected as 400. VARCHAR caps stay char-count (VARCHAR counts characters —
correct as-is).

## CONFIRMED, NOT FIXED

- **F7 family — already green, pinned not fixed:** nonexistent vendor
  ("vendor not found"), nonexistent partId ("unknown part id"), unknown
  partNumber, garbage/missing numeric ids ("… must be numeric",
  "… required") are all labelled 400s on create and addLine; rejected
  probes leave no rows behind (count assertions).
- **State machine — already green, pinned:** duplicate PO number → 409
  Duplicate (uq_po_number); partial → received status derivation;
  fully-received-line replay → 409 Duplicate writing nothing; received-line
  delete → 409 State (append-only movements); receive on a closed PO → 409
  State; missing PO/line/cross-PO line → 404 NotFound.
- **Atomic receive-all** (`{}` body): posts every remaining part line in
  one transaction and flips the PO to received — pinned.
- **Page `/calculate` on a missing PO** is a no-op 302 redirect; the
  follow-up detail GET is the 404. Legacy shape, documented, not a defect.
- **Receive quantity width** needs no guard: over-receipt is checked
  against the ordered quantity (already ≤ DECIMAL(18,4) max), so the
  movement insert cannot overflow. Confirmed by construction.
- **Inventory guards** already green: zero/null delta, unknown/non-stock
  part, garbage delta strings (page and API), negative-on-hand under the
  REJECT policy — all labelled 400s.

## SUSPECTED

- The house `cap()` is char-count in every other module; where those columns
  are TEXT (not VARCHAR), the same byte-count hole as F4-2 may exist
  (out of domain — not probed). The `capText` pattern in `PurchasingService`
  is the ready template.
- API body-shape 400s (non-object line entries, unreadable bodies) ride on
  `GlobalExceptionHandler` mappings — confirmed 400 by probe, but the
  handler itself is out of domain.

## HANDOFF (integrator)

- Nothing blocking. If other lanes want byte-capped TEXT fields, promote
  `PurchasingService.capText` to a shared util rather than duplicating it.
- `EngineWorkorderTest.fullLifecycleWithArPosting` failed once on this
  lane's first full-suite run (409 vs 200) but was green alone (9/9) and
  green on the full-suite re-run — ambient shared-DB churn, the same family
  as the pre-existing `EngineReportsArMktFixTest`
  (custSourceDocumentsUnmigratedSourceGap) noted in
  FX-WO-STATUS-WORDING.md. Not fixed (out of domain).

## PROBE MATRIX

All rows: MockMvc against the shared disposable DB (shop 363), fixtures in
`@AfterEach`-cleaned TEST-prefixed tokens; verdicts after fixes.

| Surface | Probe | Verdict |
|---|---|---|
| POST /api/v1/purchasing | happy 201 + stored head/lines | 201 ✓ |
| POST /api/v1/purchasing | duplicate PO number | 409 Duplicate ✓ |
| POST /api/v1/purchasing | empty lines array | 400 Validation ✓ |
| POST /api/v1/purchasing | F7 vendor/part refs (missing, garbage, unknown) | 400 labelled ✓ |
| POST /api/v1/purchasing | F4 poNumber 81 / exactly 80 | 400 / 201 untruncated ✓ (fixed) |
| POST /api/v1/purchasing | F4 description 501 / exactly 500 (catalog + free) | 400 / 201 untruncated ✓ (fixed) |
| POST /api/v1/purchasing | F4 quantity 16-digit, unitCost 21-digit | 400 Validation ✓ (fixed) |
| POST /api/v1/purchasing | F4 notes 65536 chars / 65538 bytes | 400 Validation ✓ (fixed) |
| POST /api/v1/purchasing | F9 garbage, rollover (2026-02-30), year-1, day-32 dates | 400 Validation ✓ (fixed) |
| POST /api/v1/purchasing | F9 garbage quantity/cost, non-object line entry | 400 Validation ✓ |
| POST /purchasing (form) | happy create → 302 detail | 302 ✓ |
| POST /api/v1/purchasing/{id}/lines | happy 201; F4 desc 501; F7 partId | 201 / 400 / 400 ✓ |
| POST /purchasing/{id}/lines/{lineId}/delete | happy 302; received line; missing | 302 / 409 State / 404 ✓ |
| POST /purchasing/{id}/calculate | refreshes cost from vendor_parts; missing PO | refreshed / 302 no-op ✓ |
| POST /purchasing/{id}/notes | notes-only keeps due date; F9 garbage + year-1; F4 65536 chars | 302 / 400 / 400 ✓ (fixed) |
| POST /api/v1/purchasing/{id}/receive | partial → received; replay; over-receipt; garbage qty/lineId; closed PO; missing PO | 200 / 409 / 400 / 400 / 409 / 404 ✓ |
| POST /api/v1/purchasing/{id}/receive `{}` | atomic receive-all → received | 200 ✓ |
| POST /purchasing/{id}/receive (form) | garbage quantity | 400 labelled ✓ |
| POST /api/v1/purchasing/{id}/close | happy; non-open; missing | 200 / 409 State / 404 ✓ |
| Service layer direct calls | F4 poNumber/description/quantity, F9 dates | Validation 400 ✓ (fixed) |
| POST /api/v1/inventory/adjustments | happy → newOnHand | 200 ✓ |
| POST /inventory/adjust (form) | happy → 302 /inventory | 302 ✓ |
| Both adjust surfaces | zero, null, garbage delta; garbage/missing partId | 400 labelled ✓ |
| Both adjust surfaces | nonexistent part; non-stock part | 400 Validation ✓ |
| POST /api/v1/inventory/adjustments | delta 15 integer digits / exactly at width | 400 / 200 ✓ |
| POST /api/v1/inventory/adjustments | reason 65536 chars / 65538 bytes / exactly 65535 | 400 / 400 / 200 ✓ (fixed) |
| POST /api/v1/inventory/adjustments | negative delta on zero on-hand (REJECT) | 400 Validation ✓ |

Batteries: `PurchasingWriteProbeTest` (12 tests) and
`InventoryAdjustProbeTest` (4 tests), both `@ActiveProfiles("dev")` against
the shared disposable DB, run under `flock -w 7200 /tmp/errs-tests.lock`.

## PRE-EXISTING TEST FAILURES

- First full-suite run of this lane (889 tests): 1 failure —
  `EngineWorkorderTest.fullLifecycleWithArPosting:98` (409 vs 200).
  Reproduced alone under the lock: class green 9/9; full-suite re-run:
  **890 tests, 0 failures, 0 errors** — ambient shared-DB churn, not this
  lane's changes (purchasing/inventory only). Not fixed — out of domain.
- Final gate: **890/0/0** under the lock (874 baseline + 16 battery tests).