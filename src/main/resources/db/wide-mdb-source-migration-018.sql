-- 018: mdb_source.original must hold the full legacy MDB.
--
-- Migration 0016 created mdb_source.original as BLOB; MySQL's BLOB
-- tops out at 65,535 bytes, so the real 188 MB legacy MDB
-- (autosdata_20260129_044001.mdb) truncated on insert ("Data too
-- long for column 'original'"). LONGBLOB carries 4 GiB. H2's BLOB is
-- already unbounded and MODE=MySQL parses the same MODIFY statement.
--
-- The empty marker table makes "effect present" detectable on both
-- dialects: the column type alone is not (a plain column probe
-- succeeds on either type). It stays out of the way of emptyShop and
-- the wipe (empty table, seed-set validation passes on [a-z0-9_]+).
-- Statement order matters for the crash window: the ALTER runs
-- first, so a failed ALTER leaves no marker and the migration
-- re-runs; the marker is recorded only after both succeed.

ALTER TABLE mdb_source MODIFY original LONGBLOB;

CREATE TABLE IF NOT EXISTS _mig_0018_wide_source (id INT PRIMARY KEY);
