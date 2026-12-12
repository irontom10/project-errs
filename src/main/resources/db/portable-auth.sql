ALTER TABLE shop_users ADD COLUMN IF NOT EXISTS is_owner BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE shops ADD COLUMN IF NOT EXISTS auth_initialized BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE shop_users u SET is_owner = TRUE
WHERE EXISTS (SELECT 1 FROM shops s WHERE s.shop_id=u.shop_id AND s.auth_initialized=FALSE) AND u.password_hash IS NOT NULL AND u.password_hash <> ''
  AND NOT EXISTS (SELECT 1 FROM shop_user_permissions p WHERE p.user_id=u.user_id)
  AND u.shop_id IS NOT NULL;
UPDATE shops s SET auth_initialized = TRUE
WHERE EXISTS (SELECT 1 FROM shop_users u WHERE u.shop_id=s.shop_id
 AND u.password_hash IS NOT NULL AND u.password_hash <> '');

CREATE TABLE IF NOT EXISTS errs_audit_events (
  event_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  actor_user_id BIGINT NOT NULL,
  action VARCHAR(16) NOT NULL,
  target VARCHAR(1024) NOT NULL,
  before_value TEXT NULL,
  after_value TEXT NULL,
  occurred_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX idx_errs_audit_shop_time(shop_id,occurred_at)
);
