-- hist-ledger-repair-014.sql
--
-- Demote structurally unbalanced POSTED journal entries to draft.
--
-- The legacy Autos2000 ledger contains unbalanced GL postings: the HIST
-- import skips zero/negative/sub-cent-rounding-to-zero lines
-- (ck_journal_line_sides) and per-entry balance violations that remain are
-- the documented legacy-defect census ("reported not repaired" —
-- tools/import_history.py docstring; DEPLOYMENT.md §8). ERRS's engine
-- invariant (JournalPoster.validateLines) requires Dr=Cr on every posted
-- entry, so these rows can never legitimately be posted; they entered the
-- database by direct import, bypassing the engine.
--
-- Repair: status posted -> draft. Reversible (flip back to 'posted'),
-- non-destructive (lines preserved as the census), and excludes the entries
-- from posted aggregates so trial-balance checks reflect real ERRS data.
-- A memo is appended to each demoted entry's description.
--
-- Idempotent: re-running matches nothing (only posted+unbalanced rows).
-- Expected on the snap20 HIST import: 167 entries demoted.

UPDATE journal_entries je
SET je.status = 'draft',
    je.description = CONCAT(COALESCE(je.description, ''),
        ' [IMPORT-REPAIR-014: unbalanced under ERRS Dr=Cr invariant; demoted from posted]')
WHERE je.status = 'posted'
  AND je.journal_entry_id IN (
    SELECT eid FROM (
      SELECT jl.journal_entry_id AS eid
      FROM journal_lines jl
      GROUP BY jl.journal_entry_id
      HAVING SUM(jl.debit) - SUM(jl.credit) <> 0
    ) u
  );

-- Verification (must return 0 rows):
-- SELECT jl.journal_entry_id
-- FROM journal_lines jl
-- WHERE jl.journal_entry_id IN (
--   SELECT journal_entry_id FROM journal_entries WHERE status = 'posted')
-- GROUP BY jl.journal_entry_id
-- HAVING SUM(jl.debit) - SUM(jl.credit) <> 0;
