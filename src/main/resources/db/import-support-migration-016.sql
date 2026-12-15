-- 016: Autos2000 import support for pre-baseline deployments.
--
-- errs_db_2 was created from the legacy raw schema and predates the
-- portable baseline (portable-v1.sql bakes these tables into H2).
-- DataUtilityController.requireImportSupport() refuses imports on
-- deployments lacking them; this migration converges MySQL/MariaDB.
--
-- external_systems/external_record_links already exist on errs_db_2
-- and are deliberately NOT touched here: the importer writes its own
-- external_systems id=1 row, and the wipe clears both tables (they are
-- not seed tables), so a wipe-then-import never collides with legacy
-- ledger rows.
--
-- Additive/idempotent: CREATE TABLE IF NOT EXISTS. No FK on
-- mdb_work_totals (the H2 baseline carries one; MySQL would require an
-- exact type match on work_orders.work_order_id and the importer does
-- not need it).

CREATE TABLE IF NOT EXISTS mdb_work_totals (
  work_order_id BIGINT PRIMARY KEY,
  labor DECIMAL(19,4), parts DECIMAL(19,4), sublet DECIMAL(19,4),
  shop_fee DECIMAL(19,4), discount DECIMAL(19,4), subtotal DECIMAL(19,4),
  tax DECIMAL(19,4), tax2 DECIMAL(19,4), total DECIMAL(19,4)
);

CREATE TABLE IF NOT EXISTS mdb_source (
  id INT PRIMARY KEY CHECK (id = 1),
  original BLOB NOT NULL,
  sha256 VARCHAR(64) NOT NULL
);

CREATE TABLE IF NOT EXISTS mdb_baseline (
  table_name VARCHAR(128) PRIMARY KEY,
  fingerprint VARCHAR(64) NOT NULL
);