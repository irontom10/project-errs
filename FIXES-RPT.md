# FIXES-RPT — QA feedback on the reports module (branch `worker/fix-rpt`)

Base: `43fe0ec` (main). Final commit: this file. All work local-only;
nothing pushed, merged or rebased by this branch.

## CONFIRMED & FIXED

### 1. Raw customer IDs leaked in report grids (`916604c`)
All 11 reports that exposed a raw `customerId`/`customer_id` column
(6 labeled "ID", 5 labeled "Customer ID") now identify customers by
business name only. `cust-history`'s `customerId` filter became an
id-or-name text filter (numeric → equality, otherwise company/first/
last LIKE); `ar-aging-detail`/`ar-statements` criteria labels changed
to "Customer ID / name" (their SQL already accepted id-or-name).
Deliberately kept (not customer identities, documented per QA):
`inventory-select` "Part ID" and `interface-exports` local/external
record IDs. Regression: `ReportCustomerIdentityTest`,
`ReportShopScopingTest`, `EngineReportsProfitTest`,
`EngineReportsHistValidationTest`, `EngineReportsArMktFixTest`,
`EngineReportExportContractTest`, `EngineReportCriteriaTest`.

### 2. Vehicle-history print behavior vs legacy (`a241ca1`)
Legacy `rptVehicleHistory` (corpus ~53680–53900) is a per-vehicle
document: Customer Information (ReportHeader) then Vehicle
Information (PageHeader) above the WO grid, "Page X of Y" footer.
With the `asset` filter selecting one vehicle, the report now
attaches both blocks as `vehicleHeader` print metadata (owner via
`asset_customer_links`, billing address, primary phone; vehicle
identity from `assets`); `print.html` renders them in the existing
paper-document classes. The paper stylesheet's `@page` rule already
prints the legacy page footer. Multi-vehicle listings carry no
header. Header fields use business identifiers only (item 1
discipline). Known schema gap, not fabricated: legacy AirCond and
DriveAxel fields have no migrated `assets` columns. Regression:
`EngineReportsVehicleTest.vehicleHistoryPrintHeaderForSingleVehicle`,
`VehicleHistoryPrintHeaderTest`.

### 3. Export-limit surface, "(2 of 5 records)" mismatch, stale counts (`602c27a`, `f15bfc7`)
- Root cause of the `gl-sources-of-funds` 400s: the count query
  counted all equity accounts while the listing kept only nonzero
  balances, so `totalCount` (5) exceeded the row set (2) and
  `ReportService.export()` rejected every export. Count now wraps
  the identical inner query; count always equals the row set.
- Same broken join shape in `gl-chart-of-accounts` and
  `bank-accounts` kept DRAFT entry lines in balances (the
  `j.status='posted'` filter sat on the entries join, not the lines).
  Dev data impact: account 1000 was off by ~35k. All three now use
  a posted-only correlated subquery, matching cash-draw/balance-sheet.
- `view.html` hardcoded the 10,000-row limit twice; it now derives
  condition and text from `ReportService.MAX_EXPORT_ROWS`, and Print
  preview / PDF / CSV buttons are disabled over the limit instead of
  submitting into a raw 400 JSON page.
- Stale javadoc family counts corrected: 119 → 107
  (`ReportApiController`), 106 → 107 (`ReportService`,
  `ReportPageController`). Registry verified: 107 families, 263
  legacy names.
- Live verification on 8094: `gl-sources-of-funds` CSV 200 with
  posted-only balances; `ar-statements` view shows the note and
  three disabled buttons; `gl-sources-of-funds` view has neither.
  Regression: `EngineReportsGlApFixTest.glListingsUsePostedBalances-
  AndMatchCounts`, `ExportLimitUxTest`.

### 4. Exit button on every page (`e368132`)
The shared titlebar fragment (`tb(title)`, 76 pages) now carries a
right-floated `a2k-toolbtn` Exit: `history.back()` when the page was
reached through the app, the A2K desktop (`/`) as fallback for deep
links. Fragment signature unchanged; no caller edits. No legacy-style
X/close button existed to replace. `errs-native.css` already hides
`.a2k-titlebar` in print media. Regression: `TitlebarExitTest`.

### Sweep evidence
Full 107-family × 4-path sweep against a private 8094 instance
(`view`/`print`/`csv`/`pdf`): 222 non-200 lines, every one an
export-limit rejection or a required-filter validation — no crashes.
After the fixes the over-limit rejections remain by design for direct
API calls, but the UI now prevents them (disabled buttons + note).

## CONFIRMED NOT FIXED (by design)
- `>10000`-row exports still reject via the API
  ("Report cannot be exported completely (10000 of N records)…").
  The limit is a product decision; QA asked for the UX, not its
  removal. The view page now disables the offending buttons.
- Required-filter 400s (e.g. `inventory-single-ro requires filters`)
  are intended validation, unchanged.

## HANDOFF (out of the reports domain — not modified here)
- Six pages hand-roll `class="a2k-titlebar"` markup instead of using
  the fragment and therefore lack the Exit control:
  `workorder/open-tickets.html`, `system/settings.html`,
  `system/pricing.html`, `system/pricing-quote.html`,
  `inventory/list.html`, `customer/pricing.html`. Fix = switch them
  to `~{internal/fragments/a2k/titlebar :: tb(...)}`; page templates
  outside `reports/` are outside this branch's modifiable domain.
- `PartSearchWildcardTest` (parts domain) is fragile by
  accumulation — see PRE-EXISTING below.
- Branch divergence: while this branch was committing, `main` took a
  partial merge (`d3edbe4`) of `916604c` + `e368132` + `94f623d`.
  `94f623d` was subsequently split on this branch into `a241ca1`
  (item 2) + `602c27a` (GL fix) with byte-identical trees
  (`git diff 94f623d 602c27a` is empty), so a future rebase/merge
  skips the duplicates automatically; only `f15bfc7` (export-limit
  UX + javadocs) and this report are new relative to `d3edbe4`.
  Main also carries other lanes (fix-acct templates etc.) that this
  branch deliberately does not contain.

## PRE-EXISTING TEST FAILURES
- `PartSearchWildcardTest.wildcardCharactersMatchLiterally` failed in
  the final full suite (397 run, 1 failure). Root cause: the test
  inserts 3 uniquely-suffixed parts into the persistent dev DB with
  no cleanup, then asserts its fixture appears on page 1 (size 25)
  of `parts.list("10%Y", 1, 25)`; `ORDER BY part_number ASC` plus
  143 accumulated `XW*` fixtures (177 total matches) pushes the
  current run's fixture off the first page. Unrelated to this
  branch: `git diff main...HEAD` touches nothing under `parts/` or
  `PartService`. Suggested fix (parts domain): scope the assertion
  to a filtered page or clean up fixtures in `@AfterEach`.

## Notes
- Test command used throughout:
  `flock -w 7200 /tmp/errs-tests.lock ./mvnw test [-Dtest=...]`.
- A private dev instance on port 8094 (keepalive loop, log
  `/tmp/opencode/errs-rpt-8094.log`) was left running on the final
  code for spot-checking; it serves shop 363 of `errs_db_2` and was
  never used for DDL.