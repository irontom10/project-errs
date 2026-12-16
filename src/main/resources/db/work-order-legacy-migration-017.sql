-- 017: work_orders legacy Status/Type columns for the Autos2000
-- import.
--
-- errs_db_2 was created from the legacy raw schema and predates the
-- portable baseline (portable-v1.sql carries legacy_status and
-- legacy_type inline in work_orders). AutosImport preserves the
-- legacy Status/Type values in these columns; without them the
-- MySQL import dies on "Unknown column 'legacy_status'".
--
-- Additive: plain ADD COLUMN. The probe (SELECT legacy_status FROM
-- work_orders LIMIT 1) succeeds on the H2 baseline, where the
-- columns are baked in, so the migration is recorded there without
-- re-running; hand-applied databases converge the same way.

ALTER TABLE work_orders ADD COLUMN legacy_status VARCHAR(40);
ALTER TABLE work_orders ADD COLUMN legacy_type VARCHAR(40);
