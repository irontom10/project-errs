# FX Import Coverage Audit (fx-import-coverage-audit)

Lane: `worker/fx-import-coverage-audit`, stacked on `e929fca` (the
canned-jobs merge). Target: every legacy table in
`autos2000/autosdata_20260129_044001.mdb` (V2003, 82 tables per
`kb/db-rowcounts.txt`) against the Java portable importer
(`AutosImport.TABLES` + dedicated `exec()` blocks +
`AutosAccountingImport`), classified with corpus/reference evidence
(`kb/corpus/Autos2000-mde-str16.txt`, `tools/import_history.py`
documented exclusions), trivial gaps fixed inline with red-green
regression tests.

Method notes: the dev DB shop 363 was populated by the Python
reference importer, not by `AutosImport` — table presence there proves
nothing about Java coverage, so every classification below comes from
the MDB enumeration, the Python reference's documented exclusion
sections and the ERRS surfaces that read the targets.

## Coverage math

82 legacy tables.

| state | tables |
|---|---|
| mapped before this lane | 24 (11 generic `TABLES` + 13 dedicated sources) |
| **fixed in this lane** | **+6 mapped tables, +2 lookup maps** (commits below) |
| in flight (estimates lane) | 4 (QE family) |
| unmapped after this lane | 46 — 2 reference-only, 24 HANDOFF, 20 legacy-internal |

After the lane: 32 of 82 legacy tables consumed by the Java importer
(13 generic + 17 dedicated + 2 lookup maps), 4 more by the estimates
lane, 46 classified below. No table is unaccounted for.

## CONFIRMED & FIXED (this lane, red-green each)

| commit | legacy → target | defect/gap and fix | test |
|---|---|---|---|
| `1780f33` | tblCustomerTypes/tblSourceofCustomer → lookup maps for `customers.customer_type`/`customer_source` | Import wrote raw codes ('Ret'/'Charge', '0'/'1'); the CustomerTypeReport/CustomerSourceReport javadocs and `backfill_customer_source_type.py` document resolved names. Codes now resolve through the lookup maps ('Ret' → 'Retail'); legacy zero/blank and unknown codes stay unset; a shop MDB without the lookup tables keeps the raw code (defensive fallback). `customer_type` left the editable set so export sync never writes a resolved name back into the code column. | `AutosImportCustomerTypeSourceTest` (2) |
| `9a7f4e1` | tblWOSublet (376 rows) → `work_order_sublets` | Unmapped. Dedicated F10 block: LineNo verbatim (`uq_wo_sublet_line`), vendor by trimmed exact CompanyName match else NULL, description falls back to the company, null costs coalesce to 0, orphan/repeat/null-LineNo rows stay in source. | `AutosImportSubletsTest` (1) |
| `d1a5717` | tblPartsAltVendors (255 rows) → `vendor_parts` | Unmapped. Dedicated block: part/vendor resolve, legacy PartNumber lands as `vendor_part_number`, duplicate (vendor, part) price-history rows collapse to the highest LineNo (the reference's `uq_vendor_part` rule; the schema carries the key as a plain index), null costs coalesce to 0. | `AutosImportAltVendorsTest` (1) |
| `4d86528` | tblReminders (6) / tblRemindersSet (12) → `maintenance_plans` + `maintenance_reminders` | Unmapped. Faithful port of the Python reference's maintenance lane: blank-name and no-positive-interval plans stay in source (`ck_maintenance_has_interval`), Sent flag derives status done/active, DateFinished/DateDue carry their DATE part, jackcess hands SHORT_DATE_TIME cells over as `java.time.LocalDateTime` (helper accepts both layouts). | `AutosImportMaintenanceTest` (1) |
| `05c2bdd` | tblInternalReminders (6 rows) → `internal_reminders` | Unmapped despite ReminderService documenting the target. Generic mapping: emp_id keeps the legacy free-form employee code (not a resolved FK), multi-line MEMO notes verbatim, IRDate/IRTime land as timestamps, shop-scoped + `external_record_links` traceable. | `AutosImportInternalRemindersTest` (1) |
| `c4cac4e` | tblStandardRecommendations (0 rows) → `standard_recommendations` | Unmapped despite migration 0019 documenting the target ("the form is a maintained surface"). Generic mapping: RecTitle verbatim, blank title stays in source (NOT NULL rule), null RecDetail lands as ''. Fixture pins the shapes frmStrdRec writes; the snap20 table is empty. | `AutosImportStandardRecommendationsTest` (1) |

Every fix followed red-green (production hunk stashed → assertion
fails → restored → passes). The six sources joined the `dedicated`
set / `TABLES` so the "retained only in source" census stays honest.

## IN FLIGHT (separate lane — do not cherry-pick here)

QE family: tblQEstimate (24) / tblQEstimateCustomers (24) /
tblQEParts (134) / tblQELabor (29) → `estimates`/`estimate_lines` on
`worker/fx-import-estimates` (`8665fea` + `84db5f4`, now on main,
stacked directly on `e929fca`). Not in this tree; the lane's FX-ESTIMATES
report documents it (818/818 suite there).

## UNMAPPED-BUT-FINE (reference-only / represented)

- **tblPayments (14393)**: represented in ERRS by
  `invoices` + `customer_payments`/allocations — the Python reference
  imports PaymentAmount as the authoritative amount and documents the
  slot decomposition (Payment2-6/PnAcct/PDateN/ARPaymentTypeN/QBn) as
  no-ERRS-columns; the Java AR lane captures the same money through
  tblARPaymentDetail → invoices + customer_payments. Not a separate
  row set (would double-count).
- **tblZipCodes (142)**: superseded — ERRS seeds `us-zips.csv`
  (41488 rows, loaded at shop init); the Python lane has a dedicated
  `tools/import_zipcodes.py`.

## HANDOFF (schema/migration/product decisions)

- **tblEmpTimeClock (151) + tblWOLaborEmpTime (674) + tblEmpTransType
  (6) → time_entries/payroll**: clock cells are time-only on an
  1899-12-30 base date, EmployeeID is free text ('SHANE', 'JAS', '2'),
  WOLaborID is mostly 0 — resolution is ambiguous; the Python
  reference documents them "out of task scope". Needs a product
  decision on employee identity and clock semantics.
- **tblPartsKits (7)**: duplicate (PartNumber, KitPartNumber) pairs
  (FLUID/+1400/2000 twice) and Quantity=0 rows collide with the
  composite PK + `ck_part_kit_qty` (quantity > 0) — data-quality
  decision before any mapping.
- **Vehicle catalog: tblMakes (228) / tblModels (576) / tblEngines
  (146) / Veh (8576) / tblA2KIntCars (20610)**: makes/models are kept
  as descriptive asset fields (the Python reference's documented
  rule); catalog normalization is out of import scope.
- **tblPartsCatUsage (1361)**: part-category usage — documented
  out-of-scope in the reference (part categories/kits family).
- **Banking CW* family (tblCWBankAccounts/CheckWriter/FirstTime/
  Payees/Preferences/TypeofAccount, 34 rows) + tblCashDraw (0)**:
  "unused modules" in the reference; migration 0022 (banking) exists —
  import scope decision belongs to the banking lane.
- **tblWOSafe (4)**: inspections — no ERRS surface yet.
- **tblAppointments (0)**: empty in snap20 (the reference notes it);
  `appointments` table exists — revisit when data appears.
- **tblGLTransactionsArchive (342)**: content-less stub rows (empty
  GL ID, zero amounts, Account ID 0) — "not modeled (kb/08 §2.5b)".
- **tblGLPreferences (684) / tblGLReportGroups (13) / tblGLReportList
  (13) / tblGLChartofAccountTypes (6)**: GL report grouping and
  preferences — no ERRS columns (the reference's chart-of-accounts
  note: Group Type/Sequence are report grouping, no ERRS columns).
- **tblPRPayType (11)**: payroll types — out of scope in the
  reference (time entries/payroll family).

## LEGACY-INTERNAL (no ERRS surface — never imported)

- **tblSec (702) / tblSecUsers (6)**: legacy logins — AutosImport
  "Never imports a login".
- **ErrorLog (62) / Paste Errors (3)**: legacy logs.
- **tblMCI / tblMCIAcct / tblMCIBkp / tblMCIInterface /
  tblMCIMarketing (6 rows)**: MCI interface config — the Python
  reference reads shop identity from tblMCI and treats the account map
  as superseded by resolved journal rows; Java shops are created at
  setup, not by import.
- **tblCLinkTemp (1) / tblTempPartLeft (129) / tblTempPartsInUse
  (194) / tblTables (27) / tblStartingNumbers (1)**: temp tables and
  bookkeeping.
- **tblCRLabor (0) / tblSpell (0)**: empty legacy.
- **tblDeletedWorkOrders (66)**: audit of already-deleted WOs.
- **tblVehicleTrans (29)**: transaction types — reference exclusion.
- **tblWOEstRev (1)**: dead all-zero stub (kb/08 O7).

## Suite state

Full suite under the lock (`flock -w 7200 /tmp/errs-tests.lock
./mvnw test`): **824 tests, 0 failures, 0 errors** — BUILD SUCCESS.
No pre-existing failures noted in this lane. The six new import
tests (`AutosImportCustomerTypeSourceTest`, `AutosImportSubletsTest`,
`AutosImportAltVendorsTest`, `AutosImportMaintenanceTest`,
`AutosImportInternalRemindersTest`, `AutosImportStandardRecommendationsTest`)
run the real importer (`AutosExchange.importSnapshot`) against fresh
portable stores — no dev DB, no ambient data.

## Notes

- Importer changes never retro-fill an existing shop: shop 363 was
  imported Dec 17 via the Python lane; the six fixes apply to future
  portable imports (and to a re-import of any shop MDB).
- `db/portable-v1.sql` needed no dialect shim: every target column
  already existed; the only SQL-level discovery was jackcess handing
  SHORT_DATE_TIME cells over as `java.time.LocalDateTime` (handled in
  the maintenance helpers, accepted alongside `java.util.Date`).
- H2GridSqlCompatTest: no new shared grid SQL was introduced (all new
  statements are placeholder INSERTs or plain SELECTs in tests).
