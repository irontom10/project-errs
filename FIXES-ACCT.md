# FIXES-ACCT.md — ERRS accounting/AP QA feedback (lane `worker/fix-acct`)

Base: `43fe0ec` (lists-r3 integrator pass). Branch commits: `c0f1e68`,
`4f892ab`, `7811f86`, this report as the final commit. Local commits only —
nothing pushed or merged.

Verification environment: private dev instance on port 8093
(`-Dspring-boot.run.profiles=dev --server.port=8093`), dev DB
`errs_db_2` shop 363 (MySQL 127.0.0.1:33080). Every page claim below was
re-checked with curl against that instance; every data claim carries its
SQL. Tests: full suite under `flock -w 7200 /tmp/errs-tests.lock ./mvnw test`
= **394 tests, 0 failures** at final commit (clean tree at base: 386).

## Page verification matrix (current tree, port 8093)

| Page | HTTP | Data rows | Notes |
|---|---|---|---|
| `/accounting/ar` | 200 | 25 | no PK column; name-only search; engine `customerBalanceSql` column |
| `/accounting/aging` | 200 | 25 | shared ListGrid, shared COUNT/row predicate |
| `/accounting/statements` | 200 | 25 | shared ListGrid; statement link keeps id (routing) |
| `/ap` | 200 | 25 | no `<th>Bill ID</th>`; id stays in row link |
| `/ap/payments` | 200 | 25 | shared ListGrid |
| `/accounting/gl` | 200 | 25 | shared ListGrid; typed 404 on missing entry |
| `/accounting/ar/392` | 200 | — | payment history = legacy apg10 columns |
| `/accounting/statement/392` | 200 | — | heading = customer name only |
| `/ap/bills/2` | 200 | — | heading generic (no invoice #), no Payment ID column |
| `/ap/payments/new?vendorId=2` | 200 | — | Invoice # column; bill id only in form values |

Typed errors verified (no Whitelabel/raw stacks): `?from=notadate` → 400
Validation panel; `/accounting/gl/999999`, `/ap/bills/999999` → 404 NotFound
panel ("journal entry not found: 999999"); `?status=bogus` → 400 Validation.
Empty states verified: "No customers match.", "No open AR." (both AR-detail
grids), "No payments recorded.", "No bills match.", "No AP payments.",
"This vendor has no open bills."

## CONFIRMED & FIXED

Jesse's report predated the merged lists-r3 ports (`63af6c0` aging,
`0a81aa2` statements, `90c51fb` gl, `62f0aeb` ap list, `2da385c` ap
payments, `43fe0ec` AR balance grids), which is why the five "broken" pages
were re-verified as working first. The leaks that remained in this lane's
domain are fixed here:

1. **AR list API searched the primary key** (`c0f1e68`).
   `AccountingService.arList` (backing `/api/v1/accounting/ar`) still had
   `CAST(customer_id AS CHAR) LIKE ?` in its q predicate while the page grid
   and its comment said "not the primary key". Predicate reduced to
   company/first/last LIKE. Regression:
   `AccountingIdentifierLeakTest.arListApiSearchDoesNotTakeThePrimaryKey`
   (numeric q finds nothing; name q still finds the customer).
2. **AR detail payment history leaked `customer_payment_id`** (`c0f1e68`).
   First column was the PK under a "Payment" header. Replaced with the
   legacy frmARCustomerPayments columns (vm/shots/apg10.png):
   Method / Reference / Received / Amount, plus a "No payments recorded."
   empty state. PK stays in the row model as a routing value.
3. **Statement heading leaked the customer PK** (`c0f1e68`).
   "STATEMENT — customer 392 — name" → "STATEMENT — name".
4. **AP surfaces leaked bill/payment PKs** (`4f892ab`).
   - `/ap/bills/{id}` titlebar `'Vendor Bill ' + bill.id` → service-built
     `title` = invoice number when present, generic "Vendor Bill" for
     imported bills without one (no fabricated identifiers).
   - Allocation grid "Payment ID" column → removed; reference column stays.
   - Pay form "Bill ID" column → removed; the id remains the checkbox value
     and the `amount_<billId>` field name (routing values).
   Regression: `ApIdentifierLeakTest` (4 tests).
5. **AR detail yellow grid had no empty state** (`7811f86`): a customer
   without invoices rendered a bare header; now "No open AR." like the
   payment grid above it.

Money-affecting surface: none of the above changes a computation — column
sets and headings only. Engine ownership respected: every balance/due/paid
value still comes from `ArService` / `ApService` expressions; the grids'
shared COUNT/row predicates and tie breakers are untouched.

## CONFIRMED NOT FIXED

None. Every item on Jesse's list is either fixed in this lane or verified
fixed by the merged lists-r3 ports (with the grid tests already in the tree).

## SUSPECTED

1. **Duplicated customer names** on the AR list / aging / statements
   Customer column ("A-1 Brantley Septic Tank Service  A-1 Brantley Septic
   Tank Service"). The shared column expression concatenates
   company + first + last; 544 imported customers carry the company name in
   *both* `company_name` and `last_name` (see HANDOFF D3), so the two parts
   render identically. The AR detail heading uses a company-preferred
   expression and shows one name. Left as is: the concatenation is the
   app-wide convention (customer maintenance list sorts/filters on the same
   parts) and the root cause is imported data, not page logic. SQL:
   `SELECT COUNT(*) FROM customers WHERE deleted_at IS NULL AND company_name
   IS NOT NULL AND company_name = last_name;` → 544 (of 10539).
2. **`EngineReportsArMktFixTest` flake** — see PRE-EXISTING below. Suspected
   shared-disposable-DB/env concurrency in the reports lane's fixture, not
   reproducible deterministically.

## HANDOFF (out of domain — SQL evidence, no repair attempted)

Imported history is read-only for this lane (CONVENTIONS.md); the following
are data/other-domain findings:

- **D1 — issued invoices with zero header totals but non-zero lines.**
  207 of the 258 zero-total issued invoices (shop 363) have invoice lines
  summing to $130,431.98. Aging "Due" and statement totals read the
  engine-trusted `invoices.total_amount`, so these rows render 0.00.
  Suspected import header-total mapping (kb/13 keeps legacy header totals
  authoritative for completed WOs; these look like partial/in-progress WOs
  imported as `issued`). 3 issued invoices also have `issued_on IS NULL`.
  ```sql
  SELECT COUNT(*) n, SUM(i.total_amount = 0) zero_total,
         SUM(i.total_amount = 0 AND ls > 0) zero_but_lines,
         SUM(CASE WHEN i.total_amount = 0 AND ls > 0 THEN ls END) missing
  FROM invoices i JOIN (SELECT invoice_id, COALESCE(SUM(line_total),0) ls
                        FROM invoice_lines GROUP BY invoice_id) x
       ON x.invoice_id = i.invoice_id
  WHERE i.shop_id = 363 AND i.status = 'issued' GROUP BY i.status;
  -- issued: n=729 (with lines), zero_total=258, zero_but_lines=207,
  --         missing=130431.98
  ```
- **D2 — vendor_bill id 2 (Abbotts Food center).** `total_amount = 0.00`,
  `bill_date`/`due_date`/`vendor_invoice_number` NULL, yet $188.02 allocated
  from vendor payments → `/ap` shows balance -188.02. It is the only
  posted bill with total 0. No posted bill with total > 0 is over-allocated
  (`paid >= total AND total > 0` → 0 rows). Imported-data artifact.
  ```sql
  SELECT b.vendor_bill_id, v.name, b.vendor_invoice_number, b.bill_date,
         b.total_amount, b.status,
         (SELECT COALESCE(SUM(a.amount),0) FROM vendor_payment_allocations a
          WHERE a.vendor_bill_id = b.vendor_bill_id) paid
  FROM vendor_bills b JOIN vendors v ON v.vendor_id = b.vendor_id
  WHERE b.shop_id = 363 AND b.vendor_bill_id = 2;
  -- 2 | Abbotts Food center | NULL | NULL | 0.00 | posted | 188.02
  ```
- **D3 — company name duplicated into `last_name`** for 544 customers
  (drives SUSPECTED #1). Query in SUSPECTED above.
- **D4 — ledger repair present.** `journal_entries` shop 363: 25827 posted /
  167 draft — the `hist-ledger-repair-014.sql` demotion of legacy-imbalanced
  entries is applied to the dev DB (DEPLOYMENT.md §8). GL list filters over
  status; drafts remain visible only via the status filter. Informational.

## PRE-EXISTING TEST FAILURES

- **`EngineReportsArMktFixTest`** (`internal/reports` + `TestEnv`, outside
  this lane's ownership). Fails ~1 run in 6: on the clean tree 1/6 standalone
  runs failed (`customerListOneRowPerCustomer`); with lane changes 1/6
  standalone and 2/3 full-suite runs failed, once per method
  (`customerListOneRowPerCustomer` once, `mailingLabelsAndPostcardsUseBillingAddress`
  once), each `expected: <5> but was: <0>`. Both assertions drive the same
  q through identical report SQL (`MktSql.customerFilter` +
  `MktSql.primaryContactAddressJoins`), so the two reports cannot disagree on
  row count for one suffix value; the intermittently-empty fixture read
  points at shared-DB/env concurrency in the reports lane, not at a query
  defect. Not fixed here. Full-suite runs with lane changes: 394 tests,
  2 of 4 runs green, the other 2 blocked only by this flake (a different
  method each time); final post-commit run: **394 / 0 failures**.
- No other failures at base or at final commit.

## Commits

```
7811f86 fix(accounting): ar detail yellow-grid empty state (fix-acct)
4f892ab fix(ap): bill heading, allocation and pay-form pk leaks (fix-acct)
c0f1e68 fix(accounting): drop pk search + pk columns from ar detail/statement (fix-acct)
```