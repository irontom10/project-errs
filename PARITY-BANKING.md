# PARITY-BANKING — Autos2000 banking / cash drawer / check writer lane

Branch `worker/parity-banking` — local commits on the wave A/B/D
merge base (`550ee38`), never pushed. Scope per the round-8 wave-C
blueprint (Priority C: cash drawer / check writer / banking parity)
and CONVENTIONS.md: money/journal only through the engine, shop
isolation on every query, migrations 0022+ lane-exclusive, private
dev instance on 127.0.0.1:8098 (dev profile, loopback), Playwright
headless verification of every implemented flow.

Legacy evidence base: `~/git/autos2000/kb` — schema
`kb/03-db-schema-raw.sql` (tblCashDraw :189-192, tblCWBankAccounts
:280-299, tblCWCheckWriter :300-316, tblCWStub :806 runtime temp,
tblCWPayees :322, tblCWPreferences :327, tblCWTypeofAccount :337,
tblPRPayType :858+), spec `kb/08-implementation-spec.md` §8.1
(cash drawer) / §8.2 (check writer + reconciliation), MDE object list
`kb/04-mde-objects.tsv` (report names :458-467, :500-501) and the
string corpus `kb/corpus/Autos2000-mde-str16.txt` (frmBankAccounts
9024-9158 + search/print 9159-9240, recon expressions 11300-11450,
CheckNum 11653, frmCashDrawEditSub 10948-11002, rptCashDraw
39876-39915, frmPRPayType 26798-26930, pay types ~79500).

## Commits (each a verified increment; locked suite green at the end)

| Commit | Surface | Evidence |
|---|---|---|
| `579cc6e` | Test unblock: StartingNumbersTest called the old 2-arg WorkOrderViewService constructor (pre-existing breakage on the base) | Suite gate unblocked; test-only change |
| `a788d08` | Migration 0022 banking lane tables (9 tables) | MySQL errs_db_2 + H2 convergence, effect probe |
| `ccc19f7` | BankingService + BankingPageController + 15 templates + BankingServiceTest (10) + BankingPageTest (2) + H2GridSqlCompatTest.bankingSqlExecutesOnH2 | 683/683 suite, PBR browser run 36/36 |
| `184c0bd` | Multi-select checkbox binding fix (frmDeposit receipt picker, frmCheckPrintDialog Print Marked: Map binding collapsed repeated names; MultiValueMap binds every value) + BankingPageTest#multiSelectCheckboxFormsBindEveryValue (red-green) | parallel-lane contribution; live-verified 2 links / 14.00 |
| `7673953` | Report-family data sources under `internal/reports/banking/**` (4 families + filters) + BankingReportsTest (1) + ReportRegistryTest 107→111 + BankingPageTest empty-state hardening | 685/685 suite |
| `a09e352` | This report: PARITY-BANKING.md + both locked-suite logs | — |

Suite logs committed alongside: `logs-banking-suite-final.log`
(SUITE_EXIT=0) and `logs-banking-suite-r8.log` — both
`flock -w 7200 /tmp/errs-tests.lock ./mvnw test`, 685 tests,
0 failures, BUILD SUCCESS.

## Migration 0022 — schema and legacy mapping

`src/main/resources/db/banking-migration-0022.sql`, MigrationRunner
entry with effect probe `bank_accounts.bank_account_id` (table-exists
assertion, never a row-count over an intentionally empty table).
Convergence proven both ways: MySQL `errs_db_2` (MigrationRunnerTest)
and H2 portable store (MigrationRunner + H2GridSqlCompatTest).
Additive only (CREATE TABLE IF NOT EXISTS), no FKs (family
convention), shop-scoped.

| Legacy table (kb/03) | ERRS table | Notes |
|---|---|---|
| tblCWBankAccounts | `bank_accounts` | + statement anchors (Starting Check Number, Last Bank Statement Date/Balance) |
| tblCWTypeofAccount | `bank_account_types` | type combo maintenance |
| tblCWCheckWriter | `check_transactions` | trans_type CHECK/Deposit/Service Charge/Returned Check (CHECK constraint); Cleared/Void/Print/Voucher flags |
| tblCWStub (runtime temp) | `check_stub_lines` | legacy kept stub lines in a temp table; ERRS persists per transaction |
| tblCWPayees | `check_payees` | payee datalist |
| tblCWPreferences | `check_writer_prefs` | letterhead + default bank account; one row per shop, upsert |
| tblCashDraw (CashDate+Amount = Opening Amount, corpus 10948-11002) | `cash_drawer_days` | UNIQUE (shop_id, cash_date); opening balance per day |
| (new, traceability) | `deposit_links` | deposit → receipt links; engine already posted the receipts |
| tblPRPayType | `pay_types` | incl. OT fields + W2 box; DefaultExpAcct nullable (documented divergence below) |

Runtime `tblTempCashDrawTotals` / `tblTempPartsOrder`-style temps are
NOT recreated: drawer totals compute on the fly from
`cash_drawer_days` + the engine's `customer_payments` tender rows.

## Domain decisions (evidence-backed)

- **Check register is an INDEPENDENT manual ledger** — kb/08 §8.2 [V]:
  no WO/AR/AP posting ever linked tblCWCheckWriter. ERRS posts no
  journal rows from it; the engine journal stays the only money path.
- **Deposits** = `trans_type='Deposit'` register rows + `deposit_links`
  to customer_payments (traceability only — the engine posted the
  receipts at receipt time). rptDepositPaySub per-method totals come
  from the linked receipts' tender rows.
- **Reconciliation expressions verbatim** (corpus 11311-11380):
  Checkbook Balance = DSum(0 + Deposit − Payment, non-void, account
  match); Balance Difference = Checkbook − Bank Balance; UnCleared
  Amount = Uncleared Deposits − Uncleared Checks with the legacy
  voided-asymmetry (voided checks excluded, voided deposits not);
  Unresolved Difference = Balance Difference − UnCleared Amount.
- **CheckNum() body unrecoverable from the corpus** — documented ERRS
  semantics: max(starting check number, used check numbers) + 1; a
  never-used account starts one past its starting number. Reported,
  not invented (probe: "next check number hint = max(starting,used)+1",
  "auto check number 501 on the row").
- **Cash drawer**: BeginBalance + Checks + Cash = "Day Ending Cash
  Draw Balance" (rptCashDraw, corpus 39876-39915); tender mapping
  payment_method CHECK → Checks, everything else → Cash.
  "Use Cash Draw" = shop_preferences `useCashDraw`, unset = enabled.
- **Writer prefs** live in the committed `check_writer_prefs` table
  (upsert), not shop_preferences `cw*` keys.
- **pay_types.DefaultExpAcct nullable** — legacy NOT NULL, but ERRS
  has no payroll consumer and a fabricated reference would violate
  the no-invented-data rule; validated against ledger_accounts when
  provided.
- **Shared SQL** (writer-prefs upsert, unlinked-receipts anti-join,
  drawer tender sums) extracted to public constants and covered by
  `H2GridSqlCompatTest.bankingSqlExecutesOnH2` on the portable H2
  dialect (real 0022 DDL).

## Report families (mission: "say so" — new families under internal/reports/banking/**)

The pre-existing report placeholders for the legacy banking names
query the wrong tables (system/CheckRegisterReport → vendor_payments,
ap/DepositReport → vendor_payments, system/CashDrawReport →
journal_entries, ap/BankAccountsReport → ledger_accounts). Four
Banking-category families now read the true 0022 tables:
`banking-check-register` (windowed Balance over non-void rows — legacy
DSum semantics), `banking-deposit` (+ deposit_links receipt counts),
`banking-cash-draw` (drawer totals + rptCashDraw formula),
`banking-bank-accounts` (master + type/bank filters). Legacy report
names stay mapped to their placeholder families (registry
zero-duplicate rule); the new families declare none.
ReportRegistryTest 107 → 111. Print infrastructure itself
(internal/reports/** + errs-paper.css) reused, not rewritten.

## Per-form disposition

| Legacy form | Disposition | Evidence |
|---|---|---|
| frmBankAccounts (+ frmBankSearchDialog / frmBankPrintDialog, type combo) | IMPLEMENTED | CRUD + search (By Bank Account Number / Bank Name / Type) + types maintenance + print with dialog titles; probe: created/edit/print checks |
| frmCheckWriter + zCheck Register (+ frmCheckSearchDialog, frmCheckPrintDialog) | IMPLEMENTED | write with auto numbering, payee datalist, cleared/void, payee search, print current/range/marked; probe: write + 501 + prints |
| frmCWStubDetail | IMPLEMENTED | stub lines persist per transaction (corpus 15026-15040); probe: "stub line persists" |
| frmDeposit (+ rptDeposit / rptDepositPaySub) | IMPLEMENTED | multi-receipt picker (MultiValueMap binding, 184c0bd), per-method totals, print; GL equivalence: engine posted receipts at receipt time, kb/08 §8.2 [V] register carried no GL linkage |
| frmCheckReconciliation / frmCheckRecRegister / uncleared views | IMPLEMENTED | control expressions verbatim (corpus 11311-11380); probe: checkbook 6.50, Balance Difference −93.50, Unresolved −100.00 |
| frmCashBegin / frmCashDate / frmCashDrawToday | IMPLEMENTED | beginning-balance prompt ("Please enter the beginning balance of the Cash Drawer."), day maintenance, date-range views; probe: opening balance + range |
| frmCashDrawEdit / frmCashDrawEditSub | IMPLEMENTED | date-range picker + per-day Opening Date/Opening Amount entry = cash_drawer_days (corpus 10948-11002); probe: day maintained + totals formula |
| frmCDSub / frmCDSubLimit | RECLASSIFIED — customer-lane handoff (correction to kb/15) | frmCDSub is a CUSTOMER-DETAIL subform, not cash drawer: `=frmCDSub.Form!WorkorderID` / `Form.frmCDSub` / `=frmCDSub.Form!Inprogress` (corpus 13287-13289, 13332, 13649-13651, 13693) sit in the frmCustomerDetail string region — same region carries `Forms!frmCustomerDetail!CustomerID` (13346/13369) beside WorkPhone/CustomerID/Spouse fields and the "Work Orders / Estimates" label. kb/15:108-109 ("cash drawer family subform; CD = cash draw") and kb/11:529-530 ("no corpus reference; purpose unverified") are name-adjacency misclassifications. Customer lane owns the decode (forbidden domain here); no banking surface invented. frmCDSubLimit stays name-only (object list 239/1915 `~sq_ffrmCDSubLimit`/35498/74411/80583) — unresolved, attributed to the same customer-detail family pending a live decode. |
| Physical drawer hardware | EXTERNAL-BLOCKED | no parallel-port/serial device on a server app; browser cash-session accounting (begin/tender/totals/print) fully implemented and verified |
| frmPRPayType (NotInList) + frmPRTypeQuickList | IMPLEMENTED | full pay-type maintenance (OT fields, W2 box, exp-acct validation) + quick list; probe: save/list/quick-list |

## Tests (red-green per feature; totals)

- `BankingServiceTest` — 10 tests: empty states, number-to-words
  (incl. pluralization/negatives), account CRUD/search/guards,
  register numbering/search/void/cleared/stubs/print-marked, writer
  prefs, recon expressions, deposits, cash drawer, pay types.
- `BankingPageTest` — 3 tests: empty states (+statusbar, legacy
  prompts; deterministic fixture clear first — banking tables are
  lane-exclusive), populated flows, multi-select checkbox binding
  (red 1-vs-2 against Map binding, green after 184c0bd).
- `BankingReportsTest` — 1 test: four families on planted fixtures
  (windowed Balance, receipt counts, drawer totals formula, filters,
  400 on malformed id, date ranges); ambient tender rows share the
  day bucket so drawer assertions are consistency-based.
- `H2GridSqlCompatTest.bankingSqlExecutesOnH2` — real 0022 DDL +
  upsert/anti-join/tender SQL on portable H2.
- `ReportRegistryTest` — 111 families, zero duplicate ids/names,
  legacy-name snapshot intact.
- Full locked suite: **685 tests, 0 failures** (two independent runs:
  `logs-banking-suite-final.log`, `logs-banking-suite-r8.log`).

## Browser inventory (Playwright/Chromium headless, 127.0.0.1:8098)

- `banking-probe-results.json` — **56/56 PASS** (form-driven probe,
  post-fix build; re-run clean after `a09e352` — final state cited
  here): owner sign-in + nav merge under Accounting Detail;
  empty states with legacy prompts + statusbar on all seven pages;
  account create/edit; register write + auto check number 501; stub
  persistence; check face print (payee + "Twelve Dollars And
  50/100"); register print; deposit multi-receipt 19.00 + print;
  drawer opening/tender mapping/formula/use-cash-draw gate/print
  reconciliation; recon −93.50/−100.00; pay types + quick list; bank
  print with dialog titles; authz — deny-all member 403,
  accounting-granted member 200, member sees the same data; JS
  health (zero pageerror/console errors) + network health (only the
  baseline favicon 404 and the intentional authz 403). Screenshots:
  10 `banking-*.png` files.
- `banking-reports-results.json` — **14/14 PASS** (independently
  reproduced after `a09e352`): registry lists all four banking
  families; every /reports/view renders 200 with a header; zero JS
  errors. Screenshots: `banking-reports-*.png`.
- `parity-banking-results.json` — 36/36 PASS (earlier PBR-seeded run
  against the pre-fix build; superseded by the probe for the deposit
  binding, retained as regression evidence).

## Cleanup proof

- Probe wrapper trap: 0 residue — banking tables, PBK users,
  PBK receipts all deleted (verified by count query after the run).
- Test fixtures marker-scoped (PBT/BRT/PBR/PBK) with @AfterEach
  deletes; `emptyStatesRenderWithStatusbarAndLegacyPrompts` clears
  every shop-363 banking fixture row first (deterministic empty
  states, never ambient-dependent — parallel-lane residue had broken
  them twice in one suite run before the hardening).
- Dev instance on 8098: stopped for the report; restarted once for
  the post-`a09e352` probe re-verification, then stopped again
  (port verified free). 8090/8091 main and 8092-8097 lane instances
  untouched.

## Unresolved live questions (for a coordinator VM pass)

1. `CheckNum()` body (corpus 11653 name-only) — ERRS documents
   max(starting, used) + 1; live confirmation pending.
2. `frmCDSubLimit` field-level layout — name-only even after the
   frmCDSub reclassification above; attributed to the
   customer-detail family (saved query `~sq_ffrmCDSubLimit`,
   corpus 1915), NOT the cash drawer; live decode belongs to the
   customer lane.
