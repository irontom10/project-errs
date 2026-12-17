# FX-PARTS.md — edge sweep: parts-domain write paths (FX-sweep-parts)

Lane `worker/fx-edge-sweep-parts` (base `40fa5a4`, main), 2026-12-17.
Scope: `internal/parts/**`, `engine/pricing/**`, `internal/vendor/**` write
paths reachable from them, defect classes F4 (width caps), F7 (FK
existence before INSERT), F9 (date/number parse via Boundary). RED test per
fix, one fix per class per service, LOCAL commits only.

Method: every `INSERT`/`UPDATE`/`DELETE` statement in the three packages was
enumerated (grep) and traced to its caller; every fixed-width column checked
against BOTH schemas (`information_schema` on errs_db_2 and
`portable-v1.sql` / `part-group-migration-008.sql` / `pricing-migration-013.sql`);
every form parse checked for a wrapped `NumberFormatException`.

## CONFIRMED & FIXED

All three fixes are F4. Widths verified identical in MySQL (errs_db_2) and
portable (portable-v1.sql) for every column capped; exactly-at-width stays
accepted (QA-3 contract); over-width is `ErrsException.Validation` with the
house message `"<field> too long (max N characters)"`.

1. **PartService — alias and vendor-part reference text** (`33b7f79`)
   - Defect: `addAlias` bound `part_aliases.alternate_number` VARCHAR(120)
     and `alias_kind` VARCHAR(20) uncapped; `addVendorPart` bound
     `vendor_parts.vendor_part_number` VARCHAR(120) uncapped. Over-width fell
     through as MariaDB 1406 → Invariant 500.
   - RED evidence: `PartRefWidthTest` failed with
     `Invariant: database failure: Data truncation: Data too long for column
     'alternate_number'` before the fix.
   - Fix: `cap(...)` at the edge on the normalized (trimmed) values; refs were
     already validated (F7 baseline kept — the test asserts a missing part ref
     still throws Validation).

2. **VendorService — all 13 form fields on create/update** (`24b5d7b`)
   - Defect: `create`/`update` bound every field raw into the `vendors`
     columns (vendor_code 100, name 200, contact_name 200, phone 40,
     email 254, address_line1/2 200, city/region 100, postal_code 20,
     country_code char(2), notes TEXT); over-width → Invariant 500, and an
     explicit null country_code → 1048 500 despite the `'US'` column default.
   - RED evidence: `VendorWidthTest` failed with `Invariant: vendor insert
     failed` before the fix.
   - Fix: one shared `VendorFields` normalization record (blank+cap per
     field) used by BOTH statements so the edge cannot drift between
     create and update; null country falls back to `"US"` before bind.
     The `vendor name required` baseline is preserved (`name()` unchanged).

3. **PartGroupService — group description and band/price numerics** (`c5f918c`)
   - Defect: `save` bound `part_groups.description` raw into VARCHAR(50)
     (1406 → 500) and the 15 band + 3 ABCD price values past their column
     widths — min/max DECIMAL(19,4), percent/ABCD DECIMAL(9,4)
     (1264 out-of-range → 500). The group-id cap used a non-house message
     ("must be 50 characters or fewer").
   - RED evidence: `PartGroupWidthTest` failed before the fix (message
     mismatch plus the Invariant leaks it asserts away).
   - Fix: description cap with the house message; group-id cap moved onto the
     same house message; numeric caps compare `abs()` against the column max
     (both signs overflow the signed columns) with
     `"<field> too large (max <plain>)"`. Labels follow the form/column
     names (`percent1`, `min1`, `b price`, …).

Verification: targeted RED→GREEN per site; owned-module battery
(`net.errs.internal.parts.*`, `net.errs.internal.vendor.*`,
`CannedJobsFkTest`, `PurchasingFkTest`) **22/22 green**; fixtures
self-cleaned (DB verified zero `FXA-`/`FXV-`/`FXG-` residue).

## CONFIRMED NOT FIXED (rules-blocked or deliberate)

1. **PartService.bulkPriceUpdate percent overflow** — `/parts/price-update`
   accepts any percent ≥ −100 (controller parses an arbitrary BigDecimal,
   service guards only the −100 floor); `ROUND(unit_price * (1+pct/100), 2)`
   overflows `part_prices.unit_price` DECIMAL(19,4) for large percents
   (e.g. `percentA=100000000000000000` with any priced part ≥ 10) → 1264 →
   Invariant 500. Reasoned, not test-proven (strict mode is proven by the
   1406s elsewhere in this sweep). Not fixed: the one-F4-fix-per-service slot
   for PartService was consumed by fix 1 above; needs a green-light for a
   second PartService F4 change (numeric bound on the percents).
2. **PartGroupPageController.dec silently zeroes garbage** — the group form's
   numeric parser returns `BigDecimal.ZERO` on `NumberFormatException`, while
   the parts form's identical-shaped parser throws
   `Validation("invalid number: …")`. No 500 leak (legacy tolerance), but the
   two forms in the same module disagree at the edge; a typo'd band becomes a
   silent 0. Report-only: unifying would change group-form behavior beyond
   the defect classes.
3. **PricingService.requireSubject shape deviation** — the customer scope
   filters `deleted_at IS NULL` and throws `NotFound` (404), not the F7 house
   shape (existence-only, Validation 400). Pre-existing deliberate scoping in
   `engine/pricing` (soft-deleted customers 404 from their profile), and
   existence IS validated before every INSERT there, so no FK 500 escapes.
   Noted for consistency, not fixed.

## SUSPECTED (report-only)

- None outstanding. Everything found during the sweep was confirmed by
  code trace + RED test, or listed above. One candidate was checked and
  cleared: `pricing_decisions.price_source` VARCHAR(120) — the source string
  concatenates at most three entries (`level`, `category N`, `customer M`)
  plus a fixed vendor-basis prefix; worst case ≈ 85 characters, safely under
  the column width.

## HANDOFF (needs a forbidden file)

- **None.** No fix required `db/**`, migrations, templates, shared test
  infra or any other lane's tree: every capped column already carries the
  identical width in errs_db_2 and the portable schema/migrations, so no
  width change or migration is pending from this lane.

## PRE-EXISTING TEST FAILURES (full suite, under lock)

Full suite: **797 run, 2 failures, 0 errors** — both are the ambient reds
documented in QA-OFFICE.md `OPEN (FX-1)` (shop 363 empty since the Dec 17
10:55 wipe-import died pre-`89a3f73`; the shop was never re-imported):

- `VehicleWritePathTest.oversizedVehicleFieldsAreRejectedAtTheEdge:136` —
  expected Validation, got NotFound (vehicle domain; empty-shop fixture).
- `ZipCodesGridTest.customerAddressFormWiresZipAutocomplete:97` — expected
  200, got 404 (customer/zip domain).

Attribution: both outside this lane's packages; the three commits only add
caps to parts/vendor/group write paths and cannot affect vehicle/zip fixture
lookups. QA-OFFICE expects both to clear after the owner re-runs the
wipe & import. The third FX-1 ambient red (`WorkOrderClosedGridTest`
numeric-sort WIP) lives in the shared tree, not this branch — green here.

## SECOND PASS — reachability notes (other classes, report-only)

- **F8 (caller-less siblings):** none in the domain. Every public write
  method has an external caller: PricingService `saveProfile`/`saveLevel`/
  `saveMatrix`/`saveContract` ← `internal/system/PricingPageController`
  (plus WO/estimate flows for `quote`/`snapshot`); PartService and
  VendorService writes ← their page and API controllers. `PartUsageService`
  is read-only by design — usage rows are import-managed (unresolved legacy
  part numbers stay free text), so it has no write edge to sweep.
- **F9 (date/number parse):** zero date/datetime parsing in any domain write
  path (no `Date.valueOf`/`LocalDate`/`LocalDateTime.parse` in
  parts/vendor/pricing); `vendor_parts.updated_at` is set by SQL
  `CURRENT_TIMESTAMP(6)`. All form numeric parses are wrapped:
  `pageNumber` → `Validation("Invalid page or page size")`,
  `dec` (parts form) → `Validation("invalid number: …")`, ABCD percents →
  `Validation("percent for PriceX must be numeric")`. No F9 defect; the
  group-form `dec` zeroing is listed under CONFIRMED NOT FIXED (2).
- **F7 (FK existence):** complete coverage — `parts.category_id` ←
  `requireCategory` (df4207c baseline, kept green); `part_aliases.part_id` ←
  `requirePart`; `vendor_parts.vendor_id`+`part_id` ← vendor existence +
  `requirePart`; `part_kit_components` both sides ← `requirePart` ×2 (plus
  self-containment check); `part_prices.price_level_id` ← code lookup with
  `Validation("unknown price level code: …")`; PricingService ←
  `requireSubject` on customer/vendor/category and part-number → NotFound in
  `saveContract`; `snapshot` writes only internally-derived values.
  Duplicate-key 1062 stays Duplicate (`uq_parts_number`,
  `uq_part_category_code`, `uq_vendor_code` via `duplicateOrInvariant`/
  Duplicate; alias/vendor-part inserts are idempotent-by-design with
  raced-row re-checks).
- **Import-managed columns (out of lane tree):** `parts.manufacturer`,
  `sku`, `unit_of_measure`, `tire_size`, `group_id`, `notes`, `active`,
  `taxable`, `is_tire`, `core_charge`, `hazardous_charge`,
  `federal_excise_tax` and `part_categories.parent_category_id` are never
  written by any parts-domain write path (`PartRequest` covers six columns
  only); they are populated by AutosImport, which lives outside this lane's
  packages. Any width caps there belong to the import lane, not this one.

## VERIFICATION LOG

- `./mvnw -q test-compile` — clean after each fix.
- `flock -w 7200 /tmp/errs-tests.lock ./mvnw test -Dtest=PartRefWidthTest,VendorWidthTest,PartGroupWidthTest`
  — RED (3 failures: Invariant leaks) → fix → GREEN (5/5).
- Owned-module battery — 22/22 green.
- Full suite under lock — 797 run, 2 pre-existing ambient failures (above).
- Commits (LOCAL, never pushed): `33b7f79`, `24b5d7b`, `c5f918c`, this report.
