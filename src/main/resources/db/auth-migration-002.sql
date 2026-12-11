-- ERRS auth migration 002: shop scoping for user accounts.
-- Legacy parity note: the legacy MDB is single-shop (tblSecUsers has no
-- shop column); ERRS serves multiple shops from one database, so each
-- account must belong to exactly one shop and can only authenticate
-- against an instance serving that shop (errs.shop-id).
--
-- Backfill is NOT hardcoded here: run the importer (which stamps the
-- imported shop_id) or the deployment backfill documented in
-- DEPLOYMENT.md §4. Accounts with NULL shop_id cannot log in anywhere
-- until an administrator of the owning shop assigns one — in practice
-- accounts are created shop-scoped by /system/users or /setup.
ALTER TABLE shop_users
  ADD COLUMN shop_id BIGINT UNSIGNED NULL AFTER employee_id;
CREATE INDEX idx_shop_users_shop ON shop_users (shop_id);