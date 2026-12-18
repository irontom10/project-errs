# FX-SYSTEM-UTILS.md — QA probe lane: the system-utils cluster
# (attachments, starting numbers, payment types, bookshelf), 2026-12-17

Lane `worker/fx-probe-system-utils` @ base `46326a7` (main): QA-probe the
system-utils cluster — AttachmentController, StartingNumbersController,
PaymentTypesController, BookshelfController/BookController — on BOTH
profiles, fix unambiguous profile-neutral defects (F4/F7/F8/F9 families
per the defect-classes reference), product-shaped findings to HANDOFF.
Local commits only; never pushed, never merged.

Ownership honored: edits confined to
`src/main/java/net/errs/internal/attachments/**` (AttachmentService),
`src/main/java/net/errs/internal/util/bookshelf/**`
(BookshelfController), `src/test/java/net/errs/**` (AttachmentTest,
BookFileErrorTest, new PortableSystemUtilsTest), and this report. ZERO
edits to AutosImport, migrations, `db/portable-v1.sql`, build files,
shared test infra (ListGrid, H2GridSqlCompatTest), the workorder /
canned / inspection / reminders / billing / parts trees, or the main
checkout (code identity of the 8091 probe target was proven by
`diff -r` before probing). StartingNumbersController,
PaymentTypesController and their services needed NO edits — both
surfaces probed clean.

Probe battery: one Python script
(`~/.hermes/cache/scratch/opencode/fx-system-utils-probe.py`, sections
A/S/P/B/K) against live instances with a no-redirect opener and SQL
ground truth via `docker exec errs-engine-db mariadb`; the portable
battery is `PortableSystemUtilsTest` (in-memory H2 via `--experiment`,
app-POST seeding per the EngineOnboardingTest pattern).

## SURFACES PROBED

Four surfaces, ten routes:

- Attachments: GET/POST `/system/attachments`, GET
  `/system/attachments/{id}/file`, POST `/system/attachments/{id}/delete`.
- Starting numbers: GET/POST `/system/starting-numbers`.
- Payment types: GET/POST `/accounting/payment-types`, POST
  `/accounting/payment-types/{index}` (rename), POST
  `/accounting/payment-types/{index}/delete`.
- Bookshelf: GET `/internal/util/books` (browse/search), GET
  `/internal/util/books/file` (download).

### Dev profile (live MySQL `errs_db_2`, shop 363)

- Pre-fix battery on the supervised 8091 instance (base code, verified
  identical to this worktree by `diff -r`): Section A 43 checks → 39
  pass, 4 fail — ALL FOUR chased to probe-script artifacts (redirect
  Location capture incl. absolute-URL follow; the orphan check used a
  valid entity id instead of 999999999; a unicode-filename substring
  assertion; the download-filename expectation vs the storage name);
  script fixed in place, re-run **44/44 pass**. Sections S **16/16**, P **28/28** (two first-run P
  fails also chased to script artifacts: usage-cell regex and a CLOSED
  WO for the terms-select check — open WO 24621 used instead), B
  **9 checks → 8 pass, 1 fail** (B7 = defect D1, expected: 8091 runs
  base code).
- Post-fix re-verification on a dedicated loopback worktree instance
  (port 8092, dev profile, seeded bookshelf root, detached; **stopped
  before reporting**, port verified free): A **44/44**, S **16/16**, P
  **28/28**, K **12/12**. One K first-run fail (K5c) chased to a probe
  expectation error: glob `sub*` legitimately matches both `sub` and
  `sub/nested.pdf` via relativePath (2 matches), expectation corrected.
- Battery coverage: upload 302 with `uploaded=<id>` redirect;
  server-generated UUID storage names; traversal filename flattened
  (`../../etc/passwd` → `passwd.txt`); sha256 recorded; zero-byte /
  oversized (>10MB) / extensionless / entity-mismatch → 400; missing
  params → 400; unknown entity → 404; download byte-exact; delete
  removes row + bytes; delete nonexistent → 404; row-without-file →
  404; garbage ids → 400; the F4 width ladder (101-char `text/*` type
  for csv — defect D2 below); starting-number upsert idempotence
  (one row), negative/above-cap/non-numeric → 400, exactly-at-cap
  9999999999 and 0 accepted, concurrent upserts serialize, `start=20000`
  drives the next WO number, `start=0` never regresses data max+1
  (18991 vs live max 18990); payment-types positional ladder (add /
  duplicate / blank / over-width 51 / separator / exactly-at-width 50
  / in-place rename preserves position / delete shifts / out-of-range
  404 / no-op rename 400 / trim), usage guard shows 523 invoices on
  term "13", WO-detail select serves the maintained list, delete leaves
  invoice history intact, empty list restores the derived fallback
  (["13"]); bookshelf empty root legitimate ("This folder is empty."),
  nested folder browse + up-one-level, file download byte-exact (txt +
  pdf), directory-as-file and trailing-slash → 404, missing file → 404,
  escaping file path → 400, glob search + negative control, escape-path
  browse (defect D1 below), blank path → root.
- SQL ground truth before/after: attachments 0 rows + empty dir,
  starting_numbers 0 rows (probe leaves defaults = 1), paymentTermsList
  unset, invoices term "13" = 523 rows untouched, audit events above
  the floor deleted. Baselines re-verified after the runs: **0 / 0 / 0**.

### Portable profile (in-memory H2, `--experiment`)

- `PortableSystemUtilsTest` (new, `src/test/java/net/errs/portable/`):
  launches `--experiment` on an ephemeral port with a @TempDir
  bookshelf root and setup token; seeds one customer through the app's
  own POST route; then proves the whole cluster on H2:
  - attachments: upload → 302 `uploaded=<id>`, list shows the file,
    byte-exact download, stored content_type/sha256/size verified in
    SQL; **D2 on H2**: 101-char `text/*` type accepted, stored capped
    at exactly 100 (H2 22001 family behaves like MySQL 1406 without
    the cap); zero-byte → 400, orphan entity → 404, garbage type → 400;
    delete removes rows AND bytes (no orphans on disk).
  - starting numbers: all six kind forms present; 777 round trip;
    **idempotent re-save keeps ONE row** (H2 upsert path verified);
    garbage kind / non-numeric / negative / above-cap → 400;
    exactly-at-cap accepted; rows deleted after.
  - payment types: add ladder with maintained order, duplicate → 400,
    width cap 50/51, **F8**: the raw pipe-delimited String slot
    round-trips through the H2 `shop_preferences` row verbatim
    (`FXPT-30|FXPT-MID|y…y(50)`); rename preserves position; delete
    shifts; row deleted after.
  - bookshelf: seeded root lists; file download byte-exact; **D1 on
    H2**: escaping browse path → 400, not 500; missing file → 404;
    search hit + negative control.
- The portable schema path is proven end-to-end: portable-v1.sql does
  NOT contain attachments/starting_numbers/shop_preferences — the
  MigrationRunner applies system-interchange-migration-0020 (etc.) on
  the portable profile, and the battery runs against that.

## CONFIRMED & FIXED

### D1 — bookshelf escaping BROWSE path: Invariant 500 → 400 Validation

- **Defect**: GET `/internal/util/books?path=../escape` (and
  `sub/../../escape`) threw the root-escape `IllegalArgumentException`
  through a bare `throws Exception` on
  `BookshelfController.browseBooks` → GlobalExceptionHandler rendered
  an Invariant 500 — while the sibling file route already carried the
  400 contract. Bad input, not a broken invariant. Reproduced on both
  live instances (B7 on 8091 pre-fix, K7 on 8092 pre-fix).
- **RED**: `BookFileErrorTest.browseEscapePathIs400NotInvariant500`
  (both escape shapes → 400). RED confirmed pre-fix.
- **Fix**: `01db77f` — catch `IllegalArgumentException` from
  `parentPath`/`listFolder` and rethrow `ErrsException.Validation`;
  the bare `throws Exception` removed from the controller.
- **GREEN**: test class 2/2; live 8092 both escape shapes → 400;
  portable H2 → 400. `BookshelfLayoutTest` still green (layout
  contract untouched).

### D2 — attachment declared content type: MySQL 1406 Invariant 500 → capped at column width

- **Defect**: the csv `text/*` exception passes ANY declared `text/*`
  type through; a 101-char type (e.g. `text/zzz…` 96 z's) overflowed
  `content_type VARCHAR(100)` → MySQL 1406 `Data too long` wrapped as
  `ErrsException$Invariant: attachment failed` → 500, with the audit
  row rolled back (no orphan). Live reference b9027bce, stack traced to
  `AttachmentService.upload` INSERT.
- **RED**:
  `AttachmentTest.declaredContentTypeIsCappedAtTheColumnWidth` (101-char
  type accepted, stored exactly 100, list still works). RED confirmed
  pre-fix (MySQL 1406 in-test).
- **Fix**: `b1e624f` — `String contentType = text(declared, 100)`, the
  same `text()` shape `file_name` already uses; both the INSERT and the
  returned record carry the capped value.
- **GREEN**: test class 8/8; live 8092 wide.csv → 302 with stored
  `LENGTH(content_type) = 100`; portable H2 → 302, capped 100.
- **Note**: cap-not-reject was chosen as canonical because the file
  name column already caps silently and the type is metadata, not
  identity; the original declared type is recoverable from the
  multipart header at upload time if a future lane wants it verbatim.

## CONFIRMED — NOT FIXED (product-shaped → HANDOFF)

- **Attachment download filename is the storage UUID, not the original
  name.** `GET /system/attachments/{id}/file` sends
  `Content-Disposition` with `file.getFileName()` (the server-generated
  UUID storage name); the user's original filename lives in
  `attachments.file_name` and is what the list page shows. A browser
  "Save link as…" therefore proposes `<uuid>.<ext>`. Legacy
  frmAttachmentManagerOneFile handed the user their own file name back.
  Product-shaped naming decision (changing it alters download UX and
  possibly collision/encoding behavior) → HANDOFF, not unilateral.
  Probe A9b recorded the behavior verbatim.

## SUSPECTED (unresolved, not probed to ground)

- **Glob search matches on relativePath, so `sub*` matches both the
  folder `sub` AND `sub/nested.pdf`** (2 matches on the seeded root).
  Verified behavior, but whether legacy search semantics were
  folder-name-only was not established against the corpus → noted for
  a parity pass, not a defect claim.

## HANDOFF

1. Download filename choice above (storage UUID vs original name) —
   needs a product decision; one-line change in
   `AttachmentService`/`AttachmentController` download path if decided.
2. Glob search semantics (relativePath vs name) — parity check against
   the legacy corpus if a lane wants certainty.
3. `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind`
   intermittency (below) — shared disposable-DB ordering artifact;
   worth a look only if it starts failing deterministically.

## PRE-EXISTING FAILURES (full suite, under `flock /tmp/errs-tests.lock`)

Two full-suite runs after the fixes, 861 tests each:

- Run 1: 3 failures — the two known below + ONE intermittent:
  `EngineReportsArMktFixTest.custTypeGroupsByMigratedKind:374`
  (cust type rows expected 2, got 0).
- Run 2: 2 failures — only the known pair.
- The intermittent class passed **8/8 standalone** (`-Dtest` run,
  EXIT=0) and passed in run 2 → recorded as a shared disposable-MariaDB
  ordering/timing artifact, NOT a lane regression (the lane touches no
  engine/report code; TestEnv fixtures are suffix-keyed per instance).

Known pre-existing pair (both FX-INSPECTIONS, reproduced verbatim in
both runs):

- `WoStatusDisplayTest.openWoGridRendersLegacyStatusWording:142`
- `BankingReportsTest.bankingFamiliesExecuteOnEmptyAndPlantedData:169`

## COMMIT LOG (local only, branch `worker/fx-probe-system-utils`)

| Hash | Commit |
|---|---|
| `01db77f` | fix(bookshelf): escaping browse path is a 400 Validation, not an Invariant 500 (D1) |
| `b1e624f` | fix(attachments): cap the declared content type at the content_type column width (100) (D2) |
| `215041f` | test(portable): system-utils cluster on in-memory H2 (portable battery) |
| (final) | this report |

## ENVIRONMENT AFTER THE LANE

- 8092 dedicated instance **stopped**, port verified free; 8090/8091
  untouched (supervised, healthy).
- Dev DB baselines restored: attachments 0 rows, starting_numbers 0
  rows, paymentTermsList unset; both attachment data dirs empty.
- Worktree clean; scratch fixtures live under
  `~/.hermes/cache/scratch/opencode/` (fx-su-books, fx-su-cache,
  fx-system-utils-probe.py).
