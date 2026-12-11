-- reminders-migration-003.sql — reminders feature shop scoping + internal
-- reminders table.
--
-- Context: legacy tblReminders (types) and tblRemindersSet (instances) are
-- imported by tools/import_history.py into maintenance_plans /
-- maintenance_reminders (kb/13-history-import.md). Those tables predate
-- shop scoping; migration 003 adds shop_id so the Reminders module can
-- enforce shop isolation (same pattern as auth-migration-002). The importer
-- stamps shop_id on new inserts; for the HIST shop-363 import run the
-- documented backfill (DEPLOYMENT.md §2).
--
-- tblInternalReminders (employee notes) had no ERRS home; it lands in
-- internal_reminders (shop-scoped).
ALTER TABLE maintenance_plans
  ADD COLUMN shop_id BIGINT UNSIGNED NULL;
ALTER TABLE maintenance_reminders
  ADD COLUMN shop_id BIGINT UNSIGNED NULL;
CREATE INDEX idx_maintenance_plans_shop
  ON maintenance_plans (shop_id);
CREATE INDEX idx_maintenance_reminders_shop
  ON maintenance_reminders (shop_id);

CREATE TABLE IF NOT EXISTS internal_reminders (
  internal_reminder_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT UNSIGNED NOT NULL,
  emp_id VARCHAR(50) NULL,
  notes TEXT NULL,
  ir_date DATETIME NULL,
  ir_time DATETIME NULL,
  KEY idx_internal_reminders_shop (shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;