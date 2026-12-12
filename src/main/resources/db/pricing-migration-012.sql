-- Explicit pricing policies. No existing price or transaction row is changed.
CREATE TABLE IF NOT EXISTS pricing_levels (
 shop_id BIGINT NOT NULL, level_code CHAR(1) NOT NULL,
 pricing_mode VARCHAR(12) NOT NULL DEFAULT 'fixed',
 labor_rate DECIMAL(19,4) NULL,
 PRIMARY KEY(shop_id, level_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS customer_pricing (
 shop_id BIGINT NOT NULL, customer_id BIGINT NOT NULL,
 labor_level CHAR(1) NOT NULL DEFAULT 'A', parts_level CHAR(1) NOT NULL DEFAULT 'A',
 negotiated_rate DECIMAL(19,4) NULL,
 PRIMARY KEY(shop_id, customer_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS pricing_matrix_tiers (
 shop_id BIGINT NOT NULL, level_code CHAR(1) NOT NULL,
 scope_kind VARCHAR(12) NOT NULL, subject_id BIGINT NOT NULL,
 cost_from DECIMAL(19,4) NOT NULL, markup_percent DECIMAL(10,4) NOT NULL,
 PRIMARY KEY(shop_id, level_code, scope_kind, subject_id, cost_from)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS customer_contract_prices (
 shop_id BIGINT NOT NULL, customer_id BIGINT NOT NULL, part_id BIGINT NOT NULL,
 unit_price DECIMAL(19,4) NOT NULL,
 PRIMARY KEY(shop_id, customer_id, part_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS pricing_decisions (
 shop_id BIGINT NOT NULL, line_kind VARCHAR(20) NOT NULL, line_id BIGINT NOT NULL,
 level_code CHAR(1) NOT NULL, price_source VARCHAR(120) NOT NULL,
 vendor_id BIGINT NULL, unit_cost DECIMAL(19,4) NULL,
 unit_price DECIMAL(19,4) NOT NULL,
 PRIMARY KEY(shop_id, line_kind, line_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
