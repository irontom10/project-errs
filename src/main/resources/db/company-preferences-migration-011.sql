-- Additive, idempotent, per-shop preferences. No legacy data overwritten.
CREATE TABLE IF NOT EXISTS shop_preferences (
    shop_id BIGINT NOT NULL,
    pref_key VARCHAR(80) NOT NULL,
    pref_value MEDIUMTEXT NOT NULL,
    PRIMARY KEY (shop_id, pref_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
