# Shared list grid

The server-rendered ListGrid contract is the new default for list pages.
Define columns with stable public keys, labels, text/number/date types and
trusted SQL expressions in Java. Use the shared head, controls and pager
fragments. Each GET form retains its filters and sort, and filter/sort
submissions restart on page one. Row mutation forms remain independent.
COUNT and row queries must share the predicate; apply sorting before LIMIT
and use a unique tie breaker. Never accept raw SQL from HTTP input or filter
only the loaded page. Numeric ranges are inclusive; dates include the
entire ending day. Nulls are not silently interpreted as zero except where
the domain already defines zero (for example an empty inventory ledger).
Keep shop scope on all ledger and financial reads.

Initial conversions: Parts Search (including work-order context and detail
selection) and Inventory List. Existing API overloads remain available.
Other list pages can adopt the same components in subsequent commits.
No new database migration is required. No old PHP/JavaScript or CDN
dependencies are imported. Search updates automatically after a short input debounce, without replacing filter controls.

Customer and vendor maintenance also use the shared grid, including customer date and credit ranges, vendor balance ranges, and stable sorting. The vendor balance expression is centralized in ApService and now explicitly scopes bills and payments to the served shop; no posted transaction is changed. Existing customer and vendor list API methods remain available.

## User-visible identifiers
Database primary keys are internal routing, selection and persistence values only. Do not show them as list columns, search fields, headings, labels or editable user inputs. Use business identifiers (part number, work-order number, invoice number, vendor code) or names and contextual descriptions. Keep IDs in links and hidden form values; use the unique internal key as a deterministic SQL tie breaker. Do not replace a surrogate key with a fabricated business identifier. This is a UI convention, not an authorization mechanism.

## Live filtering
Opt in with data-live-list on the GET form and errs-list-body on its result tbody. The shared HTMX driver debounces input by 250 ms, sends the full current filter state, replaces only the result body and pager, and ignores superseded responses. Changes restart at page one; native sort/pagination and explicit business actions retain their submitter. The URL is replaced after a successful update. Non-JavaScript browsers retain a Search fallback. Parts selection and customer delete selection are reset after a result swap; customer batch deletion locks live updates while it runs. Inventory valuation remains explicit, never part of live search.
