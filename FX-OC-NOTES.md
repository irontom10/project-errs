# FX-OC-NOTES — CustomerService F4 remainder: TEXT byte caps (fx-fix-oc-notes-width)

- Branch `worker/fx-oc-notes-width`, cut from main at `ccefec6`
  (merge of fx-probe-wo-aux-surfaces).
- Commits: `42d3c00` (RED battery), `818983d` (fix), `40b1bd2`
  (pin flip), this report commit. Local only — nothing pushed.
- Queue item: FX-WO-AUX HANDOFF #1 — `customers.notes` and
  `customers.internal_comments` are TEXT (65535 BYTES) and were the
  only customer-domain columns without a width cap; over-width input
  hit MySQL 1406 -> Invariant -> 500. Reachable from the OC customer
  form (textarea has no maxlength) and the customer detail page.
- Environment: shared disposable MySQL (docker `errs-engine-db`, port
  33080, `errs_db_2`, shop 363), `@ActiveProfiles("dev")`; portable
  coverage on the DEFAULT H2 profile (`--experiment` launch); test
  steps under `flock -w 7200 /tmp/errs-tests.lock`.
- Fixture hygiene: customers planted through the service, tracked by
  id, removed id-scoped via `TestEnv.deleteCustomerFixtures` in
  `@AfterEach`; over-width creates are rejected before INSERT, so
  rejected probes leave no row.

## CONFIRMED & FIXED

**The defect (both observed shapes, one defect class).**

- Dev/MySQL: `CustomerService.create()`/`update()` inserted
  `blank(f.get("notes"))` / `blank(f.get("internalComments"))` with
  no width cap (every VARCHAR was capped by QA-7, the TEXT pair was
  not). Over-width input reached MySQL strict mode and escaped as
  `ErrsException.Invariant` (MySQL 1406) -> 500. RED evidence:
  `CustomerNotesWidthTest` — 4 over-width CJK probes (notes and
  internal_comments x create and update) all threw
  `ErrsException.Invariant` instead of the 400 `Validation` contract.
- Portable/H2 (the trap the brief called out): H2 maps TEXT to CLOB,
  which is unbounded — the same over-width payload did NOT error on
  H2; the create silently succeeded (302 redirect). A fix that only
  "handled the MySQL error" would have left the portable profile
  accepting over-width input. RED evidence:
  `CustomerNotesWidthPortableTest` — first over-width probe expected
  400, got 302. This is why the cap lives server-side, before the
  store, and why both profiles were required to hold.

**The fix (house shape, both columns, both write paths).**

`CustomerService` (818983d):

- `NOTES_MAX = 65535` constant (TEXT byte width, utf8mb4).
- `capText(String, int maxBytes, String field)` — the house pattern
  copied from `PurchasingService.capText` / `LaborService.capText`:
  UTF-8 BYTE count, never characters (21845 CJK chars = 65535 bytes;
  +1 ASCII = 65536 bytes but only 21846 characters — a char-count cap
  would leak through), `Validation` message house style
  `"<field> too long (max 65535 bytes)"`, null passes through.
- Applied at BOTH entry points: `create()` (the INSERT that used to
  bind `blank(...)` directly) and `update()` (the UPDATE SET pair),
  once per column class — `notes` and `internalComments` capped
  through the same helper on both paths.
- The existing QA-7 `cap()` character caps on the VARCHARs are
  untouched; no other customer field was re-swept (per the item).

**RED -> GREEN evidence.**

- RED (pre-fix, alone under the lock): `CustomerNotesWidthTest` +
  `CustomerNotesWidthPortableTest` — 6 run, 5 failures: the 4 dev
  probes threw `Invariant` (the observed 500 shape), the portable
  probe got 302 instead of 400 (silent H2 CLOB pass); the
  exactly-at-width control (21845 CJK = 65535 bytes, both columns,
  persisted + round-tripped) was green pre-fix, proving the probes
  fail for the right reason.
- GREEN (post-fix, alone under the lock):
  `CustomerNotesWidthTest` (5) + `CustomerNotesWidthPortableTest` (1)
  + `WoAuxSurfacesProbeTest` (17) = 23 run, 0 failures.
- Full suite under the lock: 971 run, 1 failure — the documented
  pre-existing failure below (baseline 965 + 6 new tests). No other
  red, no parallel-lane collision reruns needed.

**The pin flip (40b1bd2).**

`WoAuxSurfacesProbeTest.ocFormNotesBeyondTheTextWidthSurfaceThe
CustomerDomainGap` -> `ocFormNotesOverTextWidthKeepThe400Contract`:
the OC-form probe that pinned the observed 500/Invariant shape now
posts an over-width CJK payload (21845 CJK + "X" = 65536 bytes) to
`POST /workorders/oc/customers` and asserts 400 + model
`kind=Validation` + message `notes too long (max 65535 bytes)`. The
pin existed to record the defect; it now records the contract.

**maxlength hint: deliberately NOT added.** The mission allowed an
optional additive maxlength on the notes/internal_comments textareas.
`maxlength` counts CHARACTERS; against a BYTE cap a character-based
hint would be misleading for CJK input (65535 CJK chars = 196605
bytes, well over the cap, yet "within" maxlength=65535). The
server-side 400 is the contract; adding a false-confidence client
hint was judged worse than none.

## SUSPECTED

- **`customer_contacts.notes` — same defect class, adjacent table,
  NOT fixed (out of item scope).** Live MySQL
  `SHOW COLUMNS FROM customer_contacts LIKE 'notes'` returns `text`,
  and `CustomerService.addContact()` binds `blank(f.get("notes"))`
  uncapped on the contact INSERT — the identical 1406 -> Invariant
  500 shape is reachable by posting an over-width `notes` param to
  `POST /customers/{id}/contacts`. Mitigating facts: the customer
  detail page's contact form does NOT expose a notes field (only
  name/role/email/phone/primary), so the UI surface is not affected;
  only a hand-built form post reaches it. The brief's driver-verified
  facts scoped this item to the two `customers` columns and forbade
  re-sweeping other customer fields, so this is reported, not fixed.
  If the integrator agrees it is the same F4 remainder, the fix is
  the same `capText` one-liner in `CustomerService.addContact`; the
  helper is now in place in the same class.
- The brief's claim that the two `customers` columns were "the only
  customer-domain columns without a width cap" is therefore not
  strictly true (see above); within the `customers` table itself it
  held and is now fully closed.

## HANDOFF (integrator, outside the customer domain)

- Nothing required. Optional follow-up if desired: the
  `customer_contacts.notes` cap (SUSPECTED above) — one `capText`
  call in `CustomerService.addContact`; the helper is now in place in
  the same class.
- No schema, migration, config or shared-file changes were made.
- The OC/customer textareas keep no maxlength attribute (decision
  documented in CONFIRMED & FIXED).

## PRE-EXISTING TEST FAILURES

- `EngineWorkorderTest.fullLifecycleWithArPosting` — 409 vs 200 at
  :106. Documented on merged main `ccefec6` (full-suite baseline
  965 expected, this failure known); not chased, per the brief.
- Full suite after the fix: 971 run, exactly this 1 failure.