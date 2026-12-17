-- 0021: widen errs_audit_events.action VARCHAR(16) -> VARCHAR(32).
--
-- The round-8 system/interchange lane group vocabulary overflows 16
-- (GROUP_PERMISSIONS = 17, GROUP_MEMBER_REMOVE = 19); the audit insert
-- would fail with "Data too long for column 'action'" on strict-mode
-- MySQL. Same pattern as 0018: the ALTER runs first, then an empty
-- marker table makes "effect present" detectable on both dialects (a
-- plain column probe cannot see a width change). H2 MODE=MySQL parses
-- the same MODIFY statement. Statement order matters for the crash
-- window: a failed ALTER leaves no marker and the migration re-runs.
-- The marker stays out of the way of emptyShop and the wipe (empty
-- table, seed-set validation passes on [a-z0-9_]+).

ALTER TABLE errs_audit_events MODIFY action VARCHAR(32);

CREATE TABLE IF NOT EXISTS _mig_0021_audit_wide (id INT PRIMARY KEY);
