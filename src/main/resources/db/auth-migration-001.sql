-- ERRS auth migration 001: per-user module permissions.
-- Legacy parity: tblSecUsers (SecUser/SecPassoword) + tblSec
-- (SecUserID/SecHeadID/SecItemID/Access) in the legacy MDB. ERRS models
-- the permission matrix at module granularity (nav item route segment).
-- Semantics: a user with NO rows here may access every module (legacy
-- "Owner" semantics); any row restricts to the allowed=1 modules.
CREATE TABLE IF NOT EXISTS shop_user_permissions (
  user_id     BIGINT UNSIGNED NOT NULL,
  module_key  VARCHAR(100) NOT NULL,
  allowed     TINYINT(1) NOT NULL DEFAULT 1,
  PRIMARY KEY (user_id, module_key)
);