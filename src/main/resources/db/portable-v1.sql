-- ERRS DB 2.0 baseline through 0006 and app migrations 001-010, adapted for embedded H2.
CREATE ALIAS DATE_FORMAT FOR "net.errs.portable.PortableStore.dateFormat";
CREATE TABLE schema_migrations (
  version VARCHAR(100) PRIMARY KEY,
  applied_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);

CREATE TABLE shops (
  shop_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(200) NOT NULL,
  address_line1 VARCHAR(200),
  address_line2 VARCHAR(200),
  city VARCHAR(100),
  region VARCHAR(100),
  postal_code VARCHAR(20),
  country_code CHAR(2) NOT NULL DEFAULT 'US',
  currency_code CHAR(3) NOT NULL DEFAULT 'USD',
  phone VARCHAR(40),
  active BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE customers (
  customer_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  customer_kind VARCHAR(16) NOT NULL DEFAULT 'business',
  company_name VARCHAR(200),
  first_name VARCHAR(100),
  last_name VARCHAR(100),
  customer_since DATE,
  credit_limit DECIMAL(19,2),
  tax_exempt BOOLEAN NOT NULL DEFAULT FALSE,
  tax_exemption_reference VARCHAR(100),
  notes TEXT,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
    ON UPDATE CURRENT_TIMESTAMP(6),
  deleted_at DATETIME(6),
  CONSTRAINT ck_customers_kind CHECK (customer_kind IN ('person','business')),
  CONSTRAINT ck_customers_credit CHECK (credit_limit IS NULL OR credit_limit >= 0),
  INDEX idx_customers_company (company_name),
  INDEX idx_customers_name (last_name, first_name)
);

CREATE TABLE customer_contacts (
  contact_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  customer_id BIGINT NOT NULL,
  name VARCHAR(200) NOT NULL,
  role_name VARCHAR(100),
  email VARCHAR(254),
  phone VARCHAR(40),
  is_primary BOOLEAN NOT NULL DEFAULT FALSE,
  notes TEXT,
  CONSTRAINT fk_customer_contacts_customer FOREIGN KEY (customer_id)
    REFERENCES customers(customer_id),
  INDEX idx_customer_contacts_customer (customer_id)
);

CREATE TABLE customer_addresses (
  address_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  customer_id BIGINT NOT NULL,
  address_kind VARCHAR(20) NOT NULL,
  recipient VARCHAR(200),
  address_line1 VARCHAR(200) NOT NULL,
  address_line2 VARCHAR(200),
  city VARCHAR(100),
  region VARCHAR(100),
  postal_code VARCHAR(20),
  country_code CHAR(2) NOT NULL DEFAULT 'US',
  CONSTRAINT ck_customer_address_kind CHECK (address_kind IN ('billing','shipping','service','other')),
  CONSTRAINT fk_customer_addresses_customer FOREIGN KEY (customer_id)
    REFERENCES customers(customer_id),
  INDEX idx_customer_addresses_customer (customer_id)
);

-- 0023: alternate customer contacts (legacy tblCustomersAlt;
-- qryCustomersAltCustomer / ~sq_cfrmCustomerAltSub datasheet).
CREATE TABLE customer_alts (
  alt_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  customer_id BIGINT NOT NULL,
  vehicle_id BIGINT NULL,
  company_name VARCHAR(50),
  contact_first_name VARCHAR(30),
  contact_last_name VARCHAR(50),
  phone_number VARCHAR(30),
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_customer_alts_customer FOREIGN KEY (customer_id)
    REFERENCES customers(customer_id),
  INDEX idx_customer_alts_customer (customer_id)
);

CREATE TABLE vendors (
  vendor_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  vendor_code VARCHAR(100),
  name VARCHAR(200) NOT NULL,
  contact_name VARCHAR(200),
  phone VARCHAR(40),
  email VARCHAR(254),
  address_line1 VARCHAR(200),
  address_line2 VARCHAR(200),
  city VARCHAR(100),
  region VARCHAR(100),
  postal_code VARCHAR(20),
  country_code CHAR(2) NOT NULL DEFAULT 'US',
  notes TEXT,
  active BOOLEAN NOT NULL DEFAULT TRUE,

  INDEX idx_vendor_code (vendor_code)
);

CREATE TABLE assets (
  asset_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  asset_kind VARCHAR(30) NOT NULL DEFAULT 'vehicle',
  unit_number VARCHAR(100),
  vin VARCHAR(50),
  serial_number VARCHAR(100),
  manufacturer VARCHAR(120),
  model VARCHAR(120),
  model_year SMALLINT,
  engine VARCHAR(120),
  transmission VARCHAR(120),
  license_plate VARCHAR(30),
  license_region VARCHAR(40),
  color VARCHAR(50),
  -- 0025: legacy tblVehicles DriveAxel/AirCond parity (Jesse Dec 17);
  -- the effect probe records 0025 without re-running on the baseline.
  drive_axel VARCHAR(20),
  air_cond VARCHAR(10),
  manufacture_date DATE,
  notes TEXT,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
    ON UPDATE CURRENT_TIMESTAMP(6),
  deleted_at DATETIME(6),
  INDEX idx_assets_vin (vin),
  INDEX idx_assets_serial (serial_number),
  INDEX idx_assets_unit (unit_number),
  INDEX idx_assets_make_model (manufacturer, model)
);

CREATE TABLE asset_customer_links (
  link_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  asset_id BIGINT NOT NULL,
  customer_id BIGINT NOT NULL,
  relationship_kind VARCHAR(20) NOT NULL DEFAULT 'owner',
  valid_from DATE,
  valid_until DATE,
  CONSTRAINT ck_asset_link_kind CHECK (relationship_kind IN ('owner','operator','bill_to','other')),
  CONSTRAINT ck_asset_link_period CHECK (valid_until IS NULL OR valid_from IS NULL OR valid_until >= valid_from),
  CONSTRAINT fk_asset_links_asset FOREIGN KEY (asset_id) REFERENCES assets(asset_id),
  CONSTRAINT fk_asset_links_customer FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
  INDEX idx_asset_links_asset (asset_id, valid_until),
  INDEX idx_asset_links_customer (customer_id)
);

CREATE TABLE employees (
  employee_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  employee_code VARCHAR(100),
  first_name VARCHAR(100) NOT NULL,
  last_name VARCHAR(100) NOT NULL,
  email VARCHAR(254),
  phone VARCHAR(40),
  hire_date DATE,
  termination_date DATE,
  -- 0024: legacy frmEmployees parity columns (fx-employee-parity);
  -- baked here so the H2 baseline converges with the MySQL ALTERs
  -- (the effect probe records 0024 without re-running). pay_type_id
  -- carries no FK in the baseline: pay_types is created by migration
  -- 0022 after this script, so the constraint lives on the ALTER side.
  middle_name VARCHAR(20),
  supervisor VARCHAR(100),
  address_line1 VARCHAR(80),
  address_line2 VARCHAR(80),
  city VARCHAR(50),
  state VARCHAR(10),
  zip VARCHAR(20),
  home_phone VARCHAR(40),
  pay_type_id BIGINT,
  pay DECIMAL(19,4),
  ssn VARCHAR(18),
  birth_date DATE,
  last_review DATE,
  next_review DATE,
  emerg_notify VARCHAR(200),
  current_status VARCHAR(16),
  comments TEXT,
  sex_male BOOLEAN,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  CONSTRAINT ck_employee_dates CHECK (termination_date IS NULL OR hire_date IS NULL OR termination_date >= hire_date),
  UNIQUE KEY uq_employee_code (employee_code)
);

CREATE TABLE shop_users (
  user_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  employee_id BIGINT,
  username VARCHAR(100) NOT NULL,
  password_hash VARCHAR(255) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_shop_user_name (username),
  UNIQUE KEY uq_shop_user_employee (employee_id),
  CONSTRAINT fk_shop_users_employee FOREIGN KEY (employee_id) REFERENCES employees(employee_id)
);

CREATE TABLE part_categories (
  category_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  category_code VARCHAR(100),
  name VARCHAR(150) NOT NULL,
  parent_category_id BIGINT,
  UNIQUE KEY uq_part_category_code (category_code),
  CONSTRAINT fk_part_categories_parent FOREIGN KEY (parent_category_id)
    REFERENCES part_categories(category_id)
);

CREATE TABLE parts (
  part_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  part_number VARCHAR(100) NOT NULL,
  description VARCHAR(500) NOT NULL,
  category_id BIGINT,
  manufacturer VARCHAR(150),
  sku VARCHAR(100),
  unit_of_measure VARCHAR(20) NOT NULL DEFAULT 'each',
  stock_item BOOLEAN NOT NULL DEFAULT TRUE,
  is_tire BOOLEAN NOT NULL DEFAULT FALSE,
  tire_size VARCHAR(60),
  minimum_quantity DECIMAL(18,4),
  reorder_quantity DECIMAL(18,4),
  core_charge DECIMAL(19,4) NOT NULL DEFAULT 0,
  hazardous_charge DECIMAL(19,4) NOT NULL DEFAULT 0,
  federal_excise_tax DECIMAL(19,4) NOT NULL DEFAULT 0,
  taxable BOOLEAN NOT NULL DEFAULT TRUE,
  notes TEXT,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_parts_number (part_number),
  CONSTRAINT fk_parts_category FOREIGN KEY (category_id) REFERENCES part_categories(category_id),
  CONSTRAINT ck_parts_min_qty CHECK (minimum_quantity IS NULL OR minimum_quantity >= 0),
  CONSTRAINT ck_parts_reorder_qty CHECK (reorder_quantity IS NULL OR reorder_quantity >= 0)
);

CREATE TABLE part_aliases (
  alias_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  part_id BIGINT NOT NULL,
  alternate_number VARCHAR(120) NULL,
  alias_kind VARCHAR(20) NOT NULL DEFAULT 'alternate',
  CONSTRAINT fk_part_alias_part FOREIGN KEY (part_id) REFERENCES parts(part_id),

  INDEX idx_part_alias (part_id, alternate_number)
);

CREATE TABLE vendor_parts (
  vendor_part_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  vendor_id BIGINT NOT NULL,
  part_id BIGINT NOT NULL,
  vendor_part_number VARCHAR(120),
  last_unit_cost DECIMAL(19,4),
  updated_at DATETIME(6),
  CONSTRAINT fk_vendor_parts_vendor FOREIGN KEY (vendor_id) REFERENCES vendors(vendor_id),
  CONSTRAINT fk_vendor_parts_part FOREIGN KEY (part_id) REFERENCES parts(part_id),
  INDEX idx_vendor_part (vendor_id, part_id, vendor_part_number)
);

CREATE TABLE part_kit_components (
  kit_part_id BIGINT NOT NULL,
  component_part_id BIGINT NOT NULL,
  quantity DECIMAL(18,4) NOT NULL,
  PRIMARY KEY (kit_part_id, component_part_id),
  CONSTRAINT fk_part_kit_parent FOREIGN KEY (kit_part_id) REFERENCES parts(part_id),
  CONSTRAINT fk_part_kit_component FOREIGN KEY (component_part_id) REFERENCES parts(part_id),
  CONSTRAINT ck_part_kit_qty CHECK (quantity > 0),
  CONSTRAINT ck_part_kit_no_self CHECK (kit_part_id <> component_part_id)
);

CREATE TABLE price_levels (
  price_level_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  code VARCHAR(20) NOT NULL,
  description VARCHAR(150),
  CONSTRAINT fk_price_levels_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  UNIQUE KEY uq_price_levels_shop_code (shop_id, code)
);

CREATE TABLE part_prices (
  part_id BIGINT NOT NULL,
  price_level_id BIGINT NOT NULL,
  unit_price DECIMAL(19,4) NOT NULL,
  PRIMARY KEY (part_id, price_level_id),
  CONSTRAINT fk_part_prices_part FOREIGN KEY (part_id) REFERENCES parts(part_id),
  CONSTRAINT fk_part_prices_level FOREIGN KEY (price_level_id) REFERENCES price_levels(price_level_id),
  CONSTRAINT ck_part_prices_nonnegative CHECK (unit_price >= 0)
);

CREATE TABLE markup_tiers (
  tier_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  category_id BIGINT NOT NULL,
  cost_from DECIMAL(19,4) NOT NULL,
  cost_to DECIMAL(19,4),
  markup_percent DECIMAL(9,4) NOT NULL,
  CONSTRAINT fk_markup_category FOREIGN KEY (category_id) REFERENCES part_categories(category_id),
  CONSTRAINT ck_markup_range CHECK (cost_from >= 0 AND (cost_to IS NULL OR cost_to > cost_from)),
  CONSTRAINT ck_markup_pct CHECK (markup_percent >= 0),
  UNIQUE KEY uq_markup_from (category_id, cost_from)
);

CREATE TABLE labor_codes (
  labor_code_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(50) NOT NULL,
  title VARCHAR(200) NOT NULL,
  description TEXT,
  default_hours DECIMAL(10,3),
  taxable BOOLEAN NOT NULL DEFAULT FALSE,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_labor_code (code)
);

CREATE TABLE labor_prices (
  labor_code_id BIGINT NOT NULL,
  price_level_id BIGINT NOT NULL,
  hourly_rate DECIMAL(19,4) NOT NULL,
  PRIMARY KEY (labor_code_id, price_level_id),
  CONSTRAINT fk_labor_price_code FOREIGN KEY (labor_code_id) REFERENCES labor_codes(labor_code_id),
  CONSTRAINT fk_labor_price_level FOREIGN KEY (price_level_id) REFERENCES price_levels(price_level_id),
  CONSTRAINT ck_labor_rate CHECK (hourly_rate >= 0)
);

CREATE TABLE canned_jobs (
  canned_job_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(100),
  name VARCHAR(200) NOT NULL,
  description TEXT,
  manufacturer VARCHAR(120),
  model VARCHAR(120),
  year_from SMALLINT,
  year_to SMALLINT,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_canned_job_code (code),
  CONSTRAINT ck_canned_job_year CHECK (year_to IS NULL OR year_from IS NULL OR year_to >= year_from)
);

CREATE TABLE canned_job_lines (
  canned_job_line_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  canned_job_id BIGINT NOT NULL,
  line_number INT NOT NULL,
  line_kind VARCHAR(20) NOT NULL,
  part_id BIGINT,
  labor_code_id BIGINT,
  description TEXT NOT NULL,
  quantity DECIMAL(18,4) NOT NULL DEFAULT 1,
  unit_price_override DECIMAL(19,4),
  CONSTRAINT ck_canned_job_line_kind CHECK (line_kind IN ('part','labor','sublet','fee')),
  CONSTRAINT ck_canned_job_line_qty CHECK (quantity > 0),
  CONSTRAINT fk_canned_lines_job FOREIGN KEY (canned_job_id) REFERENCES canned_jobs(canned_job_id),
  CONSTRAINT fk_canned_lines_part FOREIGN KEY (part_id) REFERENCES parts(part_id),
  CONSTRAINT fk_canned_lines_labor FOREIGN KEY (labor_code_id) REFERENCES labor_codes(labor_code_id),
  UNIQUE KEY uq_canned_job_line (canned_job_id, line_number)
);

CREATE TABLE estimates (
  estimate_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  estimate_number VARCHAR(50) NOT NULL,
  shop_id BIGINT NOT NULL,
  customer_id BIGINT NOT NULL,
  asset_id BIGINT,
  status VARCHAR(20) NOT NULL DEFAULT 'draft',
  problem TEXT,
  notes TEXT,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  valid_until DATE,
  CONSTRAINT ck_estimate_status CHECK (status IN ('draft','sent','approved','declined','expired','void')),
  CONSTRAINT fk_estimate_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_estimate_customer FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
  CONSTRAINT fk_estimate_asset FOREIGN KEY (asset_id) REFERENCES assets(asset_id),
  UNIQUE KEY uq_estimate_number (shop_id, estimate_number),
  INDEX idx_estimate_customer (customer_id)
);

CREATE TABLE estimate_lines (
  estimate_line_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  estimate_id BIGINT NOT NULL,
  line_number INT NOT NULL,
  line_kind VARCHAR(20) NOT NULL,
  part_id BIGINT,
  labor_code_id BIGINT,
  description TEXT NOT NULL,
  quantity DECIMAL(18,4) NOT NULL DEFAULT 1,
  unit_price DECIMAL(19,4) NOT NULL,
  taxable BOOLEAN NOT NULL DEFAULT TRUE,
  CONSTRAINT ck_est_line_kind CHECK (line_kind IN ('part','labor','sublet','fee','discount')),
  CONSTRAINT ck_est_line_qty CHECK (quantity > 0),
  CONSTRAINT fk_est_line_est FOREIGN KEY (estimate_id) REFERENCES estimates(estimate_id),
  CONSTRAINT fk_est_line_part FOREIGN KEY (part_id) REFERENCES parts(part_id),
  CONSTRAINT fk_est_line_labor FOREIGN KEY (labor_code_id) REFERENCES labor_codes(labor_code_id),
  UNIQUE KEY uq_est_line_number (estimate_id, line_number)
);

CREATE TABLE work_orders (
  sales_tax_rate DECIMAL(12,8) NOT NULL DEFAULT 0,

  work_order_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_order_number VARCHAR(50) NOT NULL,
  shop_id BIGINT NOT NULL,
  customer_id BIGINT NOT NULL,
  asset_id BIGINT,
  assigned_employee_id BIGINT,
  estimate_id BIGINT,
  purchase_order_reference VARCHAR(100),
  status VARCHAR(20) NOT NULL DEFAULT 'open',
  legacy_type VARCHAR(40),
  legacy_status VARCHAR(40),
  received_at DATETIME(6),
  required_at DATETIME(6),
  completed_at DATETIME(6),
  picked_up_at DATETIME(6),
  odometer_in BIGINT,
  odometer_out BIGINT,
  engine_hours_in DECIMAL(12,2),
  engine_hours_out DECIMAL(12,2),
  complaint TEXT,
  recommendations TEXT,
  internal_notes TEXT,
  tax_exempt BOOLEAN NOT NULL DEFAULT FALSE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
    ON UPDATE CURRENT_TIMESTAMP(6),
  deleted_at DATETIME(6),
  CONSTRAINT ck_work_order_status CHECK (status IN ('open','in_progress','waiting','completed','invoiced','closed','void')),
  CONSTRAINT fk_wo_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_wo_customer FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
  CONSTRAINT fk_wo_asset FOREIGN KEY (asset_id) REFERENCES assets(asset_id),
  CONSTRAINT fk_wo_employee FOREIGN KEY (assigned_employee_id) REFERENCES employees(employee_id),
  CONSTRAINT fk_wo_estimate FOREIGN KEY (estimate_id) REFERENCES estimates(estimate_id),
  UNIQUE KEY uq_work_order_number (shop_id, work_order_number),
  INDEX idx_wo_customer_status (customer_id, status),
  INDEX idx_wo_asset (asset_id),
  INDEX idx_wo_received (received_at)
);

CREATE TABLE work_order_labor (
  work_order_labor_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_order_id BIGINT NOT NULL,
  labor_code_id BIGINT,
  employee_id BIGINT,
  line_number INT NOT NULL,
  description TEXT NOT NULL,
  estimated_hours DECIMAL(10,3),
  actual_hours DECIMAL(10,3),
  hourly_rate DECIMAL(19,4) NOT NULL,
  taxable BOOLEAN NOT NULL DEFAULT FALSE,
  warranty BOOLEAN NOT NULL DEFAULT FALSE,
  -- 0023: employee commission flag/date (legacy tblWOLabor.LComp /
  -- LCompDate; qryEmpComLabor kb/05-query-sql.sql:433).
  lcomp BOOLEAN NOT NULL DEFAULT FALSE,
  lcomp_date DATETIME(6),
  completed_at DATETIME(6),
  CONSTRAINT ck_wo_labor_hours CHECK (actual_hours IS NULL OR actual_hours >= 0),
  CONSTRAINT fk_wo_labor_order FOREIGN KEY (work_order_id) REFERENCES work_orders(work_order_id),
  CONSTRAINT fk_wo_labor_code FOREIGN KEY (labor_code_id) REFERENCES labor_codes(labor_code_id),
  CONSTRAINT fk_wo_labor_employee FOREIGN KEY (employee_id) REFERENCES employees(employee_id),
  UNIQUE KEY uq_wo_labor_line (work_order_id, line_number)
);

CREATE TABLE work_order_parts (
  work_order_part_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_order_id BIGINT NOT NULL,
  part_id BIGINT,
  vendor_id BIGINT,
  work_order_labor_id BIGINT,
  line_number INT NOT NULL,
  description VARCHAR(500) NOT NULL,
  quantity DECIMAL(18,4) NOT NULL,
  unit_price DECIMAL(19,4) NOT NULL,
  unit_cost DECIMAL(19,4),
  core_charge DECIMAL(19,4) NOT NULL DEFAULT 0,
  hazardous_charge DECIMAL(19,4) NOT NULL DEFAULT 0,
  federal_excise_tax DECIMAL(19,4) NOT NULL DEFAULT 0,
  taxable BOOLEAN NOT NULL DEFAULT TRUE,
  warranty BOOLEAN NOT NULL DEFAULT FALSE,
  -- 0023: employee commission flag/date (legacy tblWOParts.PComp /
  -- PCompDate; qryEmpComParts kb/05-query-sql.sql:434) + the line-level
  -- EmployeeID the legacy parts commission query attributes by
  -- (tblWOParts.EmployeeID — no ERRS column before 0023).
  pcomp BOOLEAN NOT NULL DEFAULT FALSE,
  pcomp_date DATETIME(6),
  employee_id BIGINT,
  completed_at DATETIME(6),

  CONSTRAINT fk_wo_part_order FOREIGN KEY (work_order_id) REFERENCES work_orders(work_order_id),
  CONSTRAINT fk_wo_part_part FOREIGN KEY (part_id) REFERENCES parts(part_id),
  CONSTRAINT fk_wo_part_vendor FOREIGN KEY (vendor_id) REFERENCES vendors(vendor_id),
  CONSTRAINT fk_wo_part_labor FOREIGN KEY (work_order_labor_id) REFERENCES work_order_labor(work_order_labor_id),
  CONSTRAINT fk_wo_part_employee FOREIGN KEY (employee_id) REFERENCES employees(employee_id),
  UNIQUE KEY uq_wo_part_line (work_order_id, line_number)
);

CREATE TABLE work_order_sublets (
  sublet_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_order_id BIGINT NOT NULL,
  vendor_id BIGINT,
  line_number INT NOT NULL,
  description TEXT NOT NULL,
  cost DECIMAL(19,4),
  sale_price DECIMAL(19,4) NOT NULL,
  taxable BOOLEAN NOT NULL DEFAULT FALSE,
  CONSTRAINT fk_wo_sublet_wo FOREIGN KEY (work_order_id) REFERENCES work_orders(work_order_id),
  CONSTRAINT fk_wo_sublet_vendor FOREIGN KEY (vendor_id) REFERENCES vendors(vendor_id),
  UNIQUE KEY uq_wo_sublet_line (work_order_id, line_number)
);

CREATE TABLE work_order_authorizations (
  authorization_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_order_id BIGINT NOT NULL,
  authorized_at DATETIME(6),
  authorized_by VARCHAR(200),
  contact_method VARCHAR(60),
  phone VARCHAR(40),
  old_approved_amount DECIMAL(19,2),
  approved_amount DECIMAL(19,2) NOT NULL,
  reason TEXT,
  recorded_by_user_id BIGINT,
  CONSTRAINT fk_wo_auth_wo FOREIGN KEY (work_order_id) REFERENCES work_orders(work_order_id),
  CONSTRAINT fk_wo_auth_actor FOREIGN KEY (recorded_by_user_id) REFERENCES shop_users(user_id),
  INDEX idx_wo_auth_order_date (work_order_id, authorized_at)
);

CREATE TABLE time_entries (
  time_entry_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  employee_id BIGINT NOT NULL,
  work_order_id BIGINT,
  work_order_labor_id BIGINT,
  entry_kind VARCHAR(20) NOT NULL DEFAULT 'labor',
  started_at DATETIME(6) NOT NULL,
  ended_at DATETIME(6),
  notes TEXT,
  CONSTRAINT ck_time_entry_kind CHECK (entry_kind IN ('labor','shift','break','other')),
  CONSTRAINT ck_time_entry_order CHECK (ended_at IS NULL OR ended_at >= started_at),
  CONSTRAINT fk_time_emp FOREIGN KEY (employee_id) REFERENCES employees(employee_id),
  CONSTRAINT fk_time_wo FOREIGN KEY (work_order_id) REFERENCES work_orders(work_order_id),
  CONSTRAINT fk_time_wo_labor FOREIGN KEY (work_order_labor_id) REFERENCES work_order_labor(work_order_labor_id),
  INDEX idx_time_employee_start (employee_id, started_at),
  INDEX idx_time_work_order (work_order_id)
);

CREATE TABLE appointments (
  appointment_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  customer_id BIGINT NOT NULL,
  asset_id BIGINT,
  assigned_employee_id BIGINT,
  starts_at DATETIME(6) NOT NULL,
  expected_minutes INT,
  status VARCHAR(20) NOT NULL DEFAULT 'scheduled',
  notes TEXT,
  CONSTRAINT ck_appointment_status CHECK (status IN ('scheduled','arrived','completed','cancelled','no_show')),
  CONSTRAINT fk_appointment_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_appointment_customer FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
  CONSTRAINT fk_appointment_asset FOREIGN KEY (asset_id) REFERENCES assets(asset_id),
  CONSTRAINT fk_appointment_employee FOREIGN KEY (assigned_employee_id) REFERENCES employees(employee_id),
  INDEX idx_appointments_shop_start (shop_id, starts_at)
);

CREATE TABLE inspection_templates (
  inspection_template_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(100) NOT NULL,
  name VARCHAR(200) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_inspection_template_code (code)
);

CREATE TABLE inspection_template_items (
  inspection_item_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  inspection_template_id BIGINT NOT NULL,
  item_code VARCHAR(100) NOT NULL,
  label VARCHAR(200) NOT NULL,
  value_kind VARCHAR(20) NOT NULL,
  unit VARCHAR(30),
  line_number INT NOT NULL,
  CONSTRAINT ck_inspection_item_kind CHECK (value_kind IN ('boolean','number','text','choice')),
  CONSTRAINT fk_inspection_item_template FOREIGN KEY (inspection_template_id)
    REFERENCES inspection_templates(inspection_template_id),
  UNIQUE KEY uq_inspection_item_code (inspection_template_id, item_code),
  UNIQUE KEY uq_inspection_item_line (inspection_template_id, line_number)
);

CREATE TABLE inspections (
  inspection_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  inspection_template_id BIGINT NOT NULL,
  work_order_id BIGINT,
  asset_id BIGINT NOT NULL,
  employee_id BIGINT,
  inspected_at DATETIME(6) NOT NULL,
  notes TEXT,
  CONSTRAINT fk_inspection_template FOREIGN KEY (inspection_template_id)
    REFERENCES inspection_templates(inspection_template_id),
  CONSTRAINT fk_inspection_work_order FOREIGN KEY (work_order_id)
    REFERENCES work_orders(work_order_id),
  CONSTRAINT fk_inspection_asset FOREIGN KEY (asset_id) REFERENCES assets(asset_id),
  CONSTRAINT fk_inspection_employee FOREIGN KEY (employee_id) REFERENCES employees(employee_id),
  INDEX idx_inspection_asset_date (asset_id, inspected_at)
);

CREATE TABLE inspection_results (
  inspection_id BIGINT NOT NULL,
  inspection_item_id BIGINT NOT NULL,
  boolean_value BOOLEAN,
  number_value DECIMAL(20,5),
  text_value TEXT,
  condition_code VARCHAR(30),
  notes TEXT,
  PRIMARY KEY (inspection_id, inspection_item_id),
  CONSTRAINT fk_inspection_result_inspection FOREIGN KEY (inspection_id)
    REFERENCES inspections(inspection_id),
  CONSTRAINT fk_inspection_result_item FOREIGN KEY (inspection_item_id)
    REFERENCES inspection_template_items(inspection_item_id)
);

CREATE TABLE maintenance_plans (
  maintenance_plan_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(200) NOT NULL,
  interval_days INT,
  interval_miles INT,
  interval_hours DECIMAL(12,2),
  active BOOLEAN NOT NULL DEFAULT TRUE,
  CONSTRAINT ck_maintenance_has_interval CHECK (
    interval_days IS NOT NULL OR interval_miles IS NOT NULL OR interval_hours IS NOT NULL)
);

CREATE TABLE maintenance_reminders (
  reminder_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  maintenance_plan_id BIGINT NOT NULL,
  asset_id BIGINT NOT NULL,
  customer_id BIGINT,
  last_service_at DATE,
  next_due_on DATE,
  next_due_mileage BIGINT,
  next_due_hours DECIMAL(12,2),
  last_notified_at DATETIME(6),
  status VARCHAR(20) NOT NULL DEFAULT 'active',
  CONSTRAINT ck_reminder_status CHECK (status IN ('active','done','disabled')),
  CONSTRAINT fk_reminder_plan FOREIGN KEY (maintenance_plan_id)
    REFERENCES maintenance_plans(maintenance_plan_id),
  CONSTRAINT fk_reminder_asset FOREIGN KEY (asset_id) REFERENCES assets(asset_id),
  CONSTRAINT fk_reminder_customer FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
  INDEX idx_reminder_due (status, next_due_on)
);

CREATE TABLE stock_locations (
  stock_location_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  code VARCHAR(50) NOT NULL,
  description VARCHAR(200),
  CONSTRAINT fk_stock_location_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  UNIQUE KEY uq_stock_location_code (shop_id, code)
);

CREATE TABLE purchase_orders (
  purchase_order_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  vendor_id BIGINT NOT NULL,
  purchase_order_number VARCHAR(80) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'draft',
  ordered_at DATETIME(6),
  expected_at DATETIME(6),
  notes TEXT,
  CONSTRAINT ck_po_status CHECK (status IN ('draft','ordered','partial','received','cancelled')),
  CONSTRAINT fk_po_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_po_vendor FOREIGN KEY (vendor_id) REFERENCES vendors(vendor_id),
  UNIQUE KEY uq_po_number (shop_id, purchase_order_number)
);

CREATE TABLE purchase_order_lines (
  purchase_order_line_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  purchase_order_id BIGINT NOT NULL,
  line_number INT NOT NULL,
  part_id BIGINT,
  description VARCHAR(500) NOT NULL,
  quantity_ordered DECIMAL(18,4) NOT NULL,
  unit_cost DECIMAL(19,4) NOT NULL,
  CONSTRAINT ck_po_line_qty CHECK (quantity_ordered > 0),
  CONSTRAINT ck_po_line_cost CHECK (unit_cost >= 0),
  CONSTRAINT fk_po_line_po FOREIGN KEY (purchase_order_id) REFERENCES purchase_orders(purchase_order_id),
  CONSTRAINT fk_po_line_part FOREIGN KEY (part_id) REFERENCES parts(part_id),
  UNIQUE KEY uq_po_line_no (purchase_order_id, line_number)
);

CREATE TABLE inventory_movements (
  movement_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  part_id BIGINT NOT NULL,
  stock_location_id BIGINT NOT NULL,
  quantity_change DECIMAL(18,4) NOT NULL,
  movement_kind VARCHAR(20) NOT NULL,
  purchase_order_line_id BIGINT,
  work_order_part_id BIGINT,
  unit_cost DECIMAL(19,4),
  reference VARCHAR(120),
  occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  recorded_by_user_id BIGINT,
  notes TEXT,
  CONSTRAINT ck_inventory_nonzero CHECK (quantity_change <> 0),
  CONSTRAINT ck_inventory_kind CHECK (movement_kind IN ('receipt','sale','return','transfer','adjustment','count','reversal')),
  CONSTRAINT fk_inv_move_part FOREIGN KEY (part_id) REFERENCES parts(part_id),
  CONSTRAINT fk_inv_move_location FOREIGN KEY (stock_location_id) REFERENCES stock_locations(stock_location_id),
  CONSTRAINT fk_inv_move_po_line FOREIGN KEY (purchase_order_line_id) REFERENCES purchase_order_lines(purchase_order_line_id),
  CONSTRAINT fk_inv_move_wo_part FOREIGN KEY (work_order_part_id) REFERENCES work_order_parts(work_order_part_id),
  CONSTRAINT fk_inv_move_user FOREIGN KEY (recorded_by_user_id) REFERENCES shop_users(user_id),
  INDEX idx_inventory_balance (part_id, stock_location_id, occurred_at),
  INDEX idx_inventory_po_line (purchase_order_line_id)
);

CREATE TABLE invoices (
  payment_terms VARCHAR(100),
  invoice_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  customer_id BIGINT NOT NULL,
  work_order_id BIGINT,
  invoice_number VARCHAR(80) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'draft',
  issued_on DATE,
  due_on DATE,
  currency_code CHAR(3) NOT NULL DEFAULT 'USD',
  bill_to_name VARCHAR(200),
  bill_to_address_line1 VARCHAR(200),
  bill_to_address_line2 VARCHAR(200),
  bill_to_city VARCHAR(100),
  bill_to_region VARCHAR(100),
  bill_to_postal_code VARCHAR(20),
  bill_to_country_code CHAR(2),
  subtotal DECIMAL(19,2) NOT NULL DEFAULT 0,
  tax_amount DECIMAL(19,2) NOT NULL DEFAULT 0,
  total_amount DECIMAL(19,2) NOT NULL DEFAULT 0,
  posted_at DATETIME(6),
  notes TEXT,
  CONSTRAINT ck_invoice_status CHECK (status IN ('draft','issued','paid','void')),
  CONSTRAINT fk_invoice_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_invoice_customer FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
  CONSTRAINT fk_invoice_wo FOREIGN KEY (work_order_id) REFERENCES work_orders(work_order_id),
  UNIQUE KEY uq_invoice_number (shop_id, invoice_number),
  UNIQUE KEY uq_invoice_customer_pair (invoice_id, customer_id),
  INDEX idx_invoice_customer_date (customer_id, issued_on),
  INDEX idx_invoice_wo (work_order_id)
);

CREATE TABLE invoice_lines (
  invoice_line_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  invoice_id BIGINT NOT NULL,
  line_number INT NOT NULL,
  line_kind VARCHAR(20) NOT NULL,
  description TEXT NOT NULL,
  quantity DECIMAL(18,4) NOT NULL,
  unit_price DECIMAL(19,4) NOT NULL,
  line_subtotal DECIMAL(19,2) NOT NULL,
  tax_amount DECIMAL(19,2) NOT NULL DEFAULT 0,
  line_total DECIMAL(19,2) NOT NULL,
  source_work_order_labor_id BIGINT,
  source_work_order_part_id BIGINT,
  source_work_order_sublet_id BIGINT,
  CONSTRAINT ck_invoice_line_kind CHECK (line_kind IN ('part','labor','sublet','fee','discount','core','tax')),
  CONSTRAINT ck_invoice_line_qty CHECK (quantity <> 0),
  CONSTRAINT fk_invoice_line_invoice FOREIGN KEY (invoice_id) REFERENCES invoices(invoice_id),
  CONSTRAINT fk_invoice_line_labor FOREIGN KEY (source_work_order_labor_id) REFERENCES work_order_labor(work_order_labor_id),
  CONSTRAINT fk_invoice_line_part FOREIGN KEY (source_work_order_part_id) REFERENCES work_order_parts(work_order_part_id),
  CONSTRAINT fk_invoice_line_sublet FOREIGN KEY (source_work_order_sublet_id) REFERENCES work_order_sublets(sublet_id),
  UNIQUE KEY uq_invoice_line_no (invoice_id, line_number)
);

CREATE TABLE customer_payments (
  customer_payment_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  customer_id BIGINT NOT NULL,
  payment_kind VARCHAR(20) NOT NULL DEFAULT 'receipt',
  payment_method VARCHAR(30) NOT NULL,
  amount DECIMAL(19,2) NOT NULL,
  received_at DATETIME(6) NOT NULL,
  reference VARCHAR(150),
  external_processor_reference VARCHAR(150),
  notes TEXT,
  CONSTRAINT ck_customer_payment_kind CHECK (payment_kind IN ('receipt','refund')),
  CONSTRAINT ck_customer_payment_amount CHECK (amount > 0),
  CONSTRAINT fk_customer_payment_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_customer_payment_customer FOREIGN KEY (customer_id) REFERENCES customers(customer_id),
  UNIQUE KEY uq_customer_payment_owner_pair (customer_payment_id, customer_id),
  INDEX idx_customer_payment_customer_time (customer_id, received_at)
);

CREATE TABLE customer_payment_allocations (
  customer_payment_id BIGINT NOT NULL,
  invoice_id BIGINT NOT NULL,
  customer_id BIGINT NOT NULL,
  amount DECIMAL(19,2) NOT NULL,
  PRIMARY KEY (customer_payment_id, invoice_id),
  CONSTRAINT ck_customer_alloc_amount CHECK (amount > 0),
  CONSTRAINT fk_customer_alloc_payment FOREIGN KEY (customer_payment_id, customer_id)
    REFERENCES customer_payments(customer_payment_id, customer_id),
  CONSTRAINT fk_customer_alloc_invoice FOREIGN KEY (invoice_id, customer_id)
    REFERENCES invoices(invoice_id, customer_id)
);

CREATE TABLE vendor_bills (
  vendor_bill_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  vendor_id BIGINT NOT NULL,
  purchase_order_id BIGINT,
  vendor_invoice_number VARCHAR(100),
  bill_date DATE,
  due_date DATE,
  status VARCHAR(20) NOT NULL DEFAULT 'draft',
  subtotal DECIMAL(19,2) NOT NULL DEFAULT 0,
  tax_amount DECIMAL(19,2) NOT NULL DEFAULT 0,
  total_amount DECIMAL(19,2) NOT NULL DEFAULT 0,
  notes TEXT,
  CONSTRAINT ck_vendor_bill_status CHECK (status IN ('draft','posted','paid','void')),
  CONSTRAINT fk_vendor_bill_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_vendor_bill_vendor FOREIGN KEY (vendor_id) REFERENCES vendors(vendor_id),
  CONSTRAINT fk_vendor_bill_po FOREIGN KEY (purchase_order_id) REFERENCES purchase_orders(purchase_order_id),
  UNIQUE KEY uq_vendor_bill_owner_pair (vendor_bill_id, vendor_id),
  INDEX idx_vendor_bill_vendor_date (vendor_id, bill_date)
);

CREATE TABLE vendor_bill_lines (
  vendor_bill_line_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  vendor_bill_id BIGINT NOT NULL,
  line_number INT NOT NULL,
  purchase_order_line_id BIGINT,
  part_id BIGINT,
  description VARCHAR(500) NOT NULL,
  quantity DECIMAL(18,4) NOT NULL,
  unit_cost DECIMAL(19,4) NOT NULL,
  line_total DECIMAL(19,2) NOT NULL,
  CONSTRAINT ck_vendor_bill_line_qty CHECK (quantity <> 0),
  CONSTRAINT fk_vendor_bill_line_bill FOREIGN KEY (vendor_bill_id) REFERENCES vendor_bills(vendor_bill_id),
  CONSTRAINT fk_vendor_bill_line_po FOREIGN KEY (purchase_order_line_id)
    REFERENCES purchase_order_lines(purchase_order_line_id),
  CONSTRAINT fk_vendor_bill_line_part FOREIGN KEY (part_id) REFERENCES parts(part_id),
  UNIQUE KEY uq_vendor_bill_line_no (vendor_bill_id, line_number)
);

CREATE TABLE vendor_payments (
  vendor_payment_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  vendor_id BIGINT NOT NULL,
  amount DECIMAL(19,2) NOT NULL,
  paid_at DATETIME(6) NOT NULL,
  payment_method VARCHAR(30) NOT NULL,
  reference VARCHAR(150),
  notes TEXT,
  CONSTRAINT ck_vendor_payment_amount CHECK (amount > 0),
  CONSTRAINT fk_vendor_payment_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_vendor_payment_vendor FOREIGN KEY (vendor_id) REFERENCES vendors(vendor_id),
  UNIQUE KEY uq_vendor_payment_owner_pair (vendor_payment_id, vendor_id)
);

CREATE TABLE vendor_payment_allocations (
  vendor_payment_id BIGINT NOT NULL,
  vendor_bill_id BIGINT NOT NULL,
  vendor_id BIGINT NOT NULL,
  amount DECIMAL(19,2) NOT NULL,
  PRIMARY KEY (vendor_payment_id, vendor_bill_id),
  CONSTRAINT ck_vendor_alloc_amount CHECK (amount > 0),
  CONSTRAINT fk_vendor_alloc_payment FOREIGN KEY (vendor_payment_id, vendor_id)
    REFERENCES vendor_payments(vendor_payment_id, vendor_id),
  CONSTRAINT fk_vendor_alloc_bill FOREIGN KEY (vendor_bill_id, vendor_id)
    REFERENCES vendor_bills(vendor_bill_id, vendor_id)
);

CREATE TABLE ledger_accounts (
  ledger_account_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  account_code VARCHAR(40) NOT NULL,
  name VARCHAR(200) NOT NULL,
  account_type VARCHAR(20) NOT NULL,
  parent_account_id BIGINT,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  CONSTRAINT ck_ledger_account_type CHECK (account_type IN ('asset','liability','equity','revenue','expense')),
  CONSTRAINT fk_ledger_account_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_ledger_account_parent FOREIGN KEY (parent_account_id)
    REFERENCES ledger_accounts(ledger_account_id),
  UNIQUE KEY uq_ledger_account_code (shop_id, account_code)
);

CREATE TABLE journal_entries (
  journal_entry_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  entry_number VARCHAR(80) NOT NULL,
  entry_date DATE NOT NULL,
  description TEXT,
  source_kind VARCHAR(30),
  source_reference VARCHAR(120),
  status VARCHAR(20) NOT NULL DEFAULT 'draft',
  posted_at DATETIME(6),
  reverses_journal_entry_id BIGINT,
  CONSTRAINT ck_journal_entry_status CHECK (status IN ('draft','posted')),
  CONSTRAINT fk_journal_shop FOREIGN KEY (shop_id) REFERENCES shops(shop_id),
  CONSTRAINT fk_journal_reverses FOREIGN KEY (reverses_journal_entry_id)
    REFERENCES journal_entries(journal_entry_id),
  UNIQUE KEY uq_journal_number (shop_id, entry_number),
  INDEX idx_journal_date (shop_id, entry_date)
);

CREATE TABLE journal_lines (
  journal_line_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  journal_entry_id BIGINT NOT NULL,
  line_number INT NOT NULL,
  ledger_account_id BIGINT NOT NULL,
  debit DECIMAL(19,2) NOT NULL DEFAULT 0,
  credit DECIMAL(19,2) NOT NULL DEFAULT 0,
  description VARCHAR(500),
  CONSTRAINT ck_journal_line_sides CHECK (
    (debit > 0 AND credit = 0) OR (credit > 0 AND debit = 0)),
  CONSTRAINT fk_journal_line_entry FOREIGN KEY (journal_entry_id) REFERENCES journal_entries(journal_entry_id),
  CONSTRAINT fk_journal_line_account FOREIGN KEY (ledger_account_id) REFERENCES ledger_accounts(ledger_account_id),
  UNIQUE KEY uq_journal_line_no (journal_entry_id, line_number)
);

CREATE TABLE external_systems (
  external_system_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  system_code VARCHAR(80) NOT NULL,
  display_name VARCHAR(200) NOT NULL,
  system_kind VARCHAR(30) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_external_system_code (system_code)
);

CREATE TABLE external_record_links (
  external_record_link_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  external_system_id BIGINT NOT NULL,
  entity_type VARCHAR(80) NOT NULL,
  local_id BIGINT NOT NULL,
  external_table VARCHAR(100) NOT NULL,
  external_id VARCHAR(150) NOT NULL,
  CONSTRAINT fk_external_link_system FOREIGN KEY (external_system_id)
    REFERENCES external_systems(external_system_id),
  UNIQUE KEY uq_external_key (external_system_id, external_table, external_id),
  UNIQUE KEY uq_external_local (external_system_id, entity_type, local_id)
);

CREATE TABLE sync_shadows (
  external_record_link_id BIGINT PRIMARY KEY,
  last_common_data JSON,
  last_common_hash BINARY(32),
  last_mdb_hash BINARY(32),
  last_mariadb_hash BINARY(32),
  mdb_deleted BOOLEAN NOT NULL DEFAULT FALSE,
  mariadb_deleted BOOLEAN NOT NULL DEFAULT FALSE,
  synchronized_at DATETIME(6),
  CONSTRAINT fk_sync_shadow_link FOREIGN KEY (external_record_link_id)
    REFERENCES external_record_links(external_record_link_id)
);

CREATE TABLE legacy_import_issues (
  legacy_import_issue_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  external_system_id BIGINT NOT NULL,
  external_table VARCHAR(100) NOT NULL,
  external_id VARCHAR(150) NOT NULL,
  source_data JSON NOT NULL,
  error_message TEXT NOT NULL,
  first_seen_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  last_seen_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  resolved_at DATETIME(6),
  CONSTRAINT fk_legacy_issue_system FOREIGN KEY (external_system_id)
    REFERENCES external_systems(external_system_id),
  UNIQUE KEY uq_legacy_import_source
    (external_system_id, external_table, external_id),
  INDEX idx_legacy_import_open (resolved_at, last_seen_at)
);

CREATE TABLE legacy_historical_rows (
  historical_row_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  external_system_id BIGINT NOT NULL,
  external_table VARCHAR(100) NOT NULL,
  external_id VARCHAR(150) NOT NULL,
  source_data JSON NOT NULL,
  disposition VARCHAR(30) NOT NULL DEFAULT 'pending_mapping',
  first_seen_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  last_seen_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_historical_external_system FOREIGN KEY (external_system_id)
    REFERENCES external_systems(external_system_id),
  UNIQUE KEY uq_historical_source
    (external_system_id, external_table, external_id),
  INDEX idx_historical_disposition (disposition, external_table)
);

CREATE TABLE sync_runs (
  sync_run_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  external_system_id BIGINT NOT NULL,
  started_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  completed_at DATETIME(6),
  status VARCHAR(20) NOT NULL DEFAULT 'running',
  imported_count INT NOT NULL DEFAULT 0,
  exported_count INT NOT NULL DEFAULT 0,
  conflict_count INT NOT NULL DEFAULT 0,
  error_message TEXT,
  CONSTRAINT ck_sync_run_status CHECK (status IN ('running','completed','partial','failed')),
  CONSTRAINT fk_sync_run_system FOREIGN KEY (external_system_id) REFERENCES external_systems(external_system_id)
);

CREATE TABLE sync_conflicts (
  sync_conflict_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  external_record_link_id BIGINT NOT NULL,
  sync_run_id BIGINT NOT NULL,
  detected_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  base_data JSON,
  mdb_data JSON,
  mariadb_data JSON,
  resolved_at DATETIME(6),
  resolution VARCHAR(30),
  CONSTRAINT fk_sync_conflict_link FOREIGN KEY (external_record_link_id)
    REFERENCES external_record_links(external_record_link_id),
  CONSTRAINT fk_sync_conflict_run FOREIGN KEY (sync_run_id) REFERENCES sync_runs(sync_run_id),
  INDEX idx_sync_conflicts_open (resolved_at, detected_at)
);

CREATE TABLE audit_events (
  audit_event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  entity_type VARCHAR(80) NOT NULL,
  entity_id BIGINT NOT NULL,
  action VARCHAR(20) NOT NULL,
  origin VARCHAR(20) NOT NULL,
  actor_user_id BIGINT,
  occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  before_data JSON,
  after_data JSON,
  correlation_id CHAR(36),
  CONSTRAINT ck_audit_action CHECK (action IN ('insert','update','delete','restore','sync','post','reverse')),
  CONSTRAINT ck_audit_origin CHECK (origin IN ('errs','autos2000','sync','system')),
  CONSTRAINT fk_audit_actor FOREIGN KEY (actor_user_id) REFERENCES shop_users(user_id),
  INDEX idx_audit_entity (entity_type, entity_id, occurred_at),
  INDEX idx_audit_time (occurred_at)
);

CREATE TABLE outbox_events (
  outbox_event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  event_uuid CHAR(36) NOT NULL,
  entity_type VARCHAR(80) NOT NULL,
  entity_id BIGINT NOT NULL,
  operation VARCHAR(20) NOT NULL,
  payload JSON NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  delivered_at DATETIME(6),
  delivery_attempts INT NOT NULL DEFAULT 0,
  last_error TEXT,
  UNIQUE KEY uq_outbox_uuid (event_uuid),
  INDEX idx_outbox_pending (delivered_at, outbox_event_id)
);

INSERT INTO schema_migrations (version) VALUES ('0001_initial_v0_1');

INSERT IGNORE INTO schema_migrations (version) VALUES
  ('0002_autos2000_nonunique_lookup_indexes'),
  ('0003_autos2000_nullable_aliases_and_import_issues'),
  ('0004_autos2000_reconciliation_and_history'),
  ('0005_autos2000_zero_quantity_part_lines'),
  ('0006_autos2000_labor_credits');

CREATE TABLE IF NOT EXISTS shop_user_permissions (
  user_id     BIGINT NOT NULL,
  module_key  VARCHAR(100) NOT NULL,
  allowed     TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (user_id, module_key)
);

ALTER TABLE shop_users
  ADD COLUMN shop_id BIGINT NULL;
CREATE INDEX idx_shop_users_shop ON shop_users (shop_id);

ALTER TABLE maintenance_plans
  ADD COLUMN shop_id BIGINT NULL;
ALTER TABLE maintenance_reminders
  ADD COLUMN shop_id BIGINT NULL;
CREATE INDEX idx_maintenance_plans_shop
  ON maintenance_plans (shop_id);
CREATE INDEX idx_maintenance_reminders_shop
  ON maintenance_reminders (shop_id);

CREATE TABLE IF NOT EXISTS internal_reminders (
  internal_reminder_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  emp_id VARCHAR(50) NULL,
  notes TEXT NULL,
  ir_date DATETIME NULL,
  ir_time DATETIME NULL,
  INDEX idx_internal_reminders_shop (shop_id)
);

ALTER TABLE customers
  ADD COLUMN internal_comments TEXT NULL;

CREATE TABLE IF NOT EXISTS zip_codes (
  zip_code_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  zip_code VARCHAR(20) NOT NULL,
  city VARCHAR(64) NOT NULL DEFAULT '',
  state VARCHAR(8) NOT NULL DEFAULT '',
  state_name VARCHAR(64) NOT NULL DEFAULT '',
  UNIQUE KEY uq_zipcodes_shop_zip (shop_id, zip_code)
);

ALTER TABLE customers
  ADD COLUMN customer_type VARCHAR(40) NULL;
ALTER TABLE customers ADD COLUMN customer_source VARCHAR(64) NULL;

CREATE TABLE IF NOT EXISTS vehicle_makes (
  make_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  name VARCHAR(255) NOT NULL,
  UNIQUE KEY uq_vehicle_makes_shop (shop_id, name)
);
CREATE TABLE IF NOT EXISTS vehicle_models (
  model_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  make_id BIGINT NULL,
  name VARCHAR(255) NOT NULL,
  UNIQUE KEY uq_vehicle_models_shop (shop_id, name),
  INDEX idx_vehicle_models_make (make_id)
);
CREATE TABLE IF NOT EXISTS vehicle_engines (
  engine_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  description VARCHAR(50) NOT NULL,
  UNIQUE KEY uq_vehicle_engines_shop (shop_id, description)
);
CREATE TABLE IF NOT EXISTS vehicle_transmissions (
  trans_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  trans_code VARCHAR(64) NOT NULL,
  description VARCHAR(50) NOT NULL,
  UNIQUE KEY uq_vehicle_trans_shop (shop_id, trans_code)
);

CREATE TABLE IF NOT EXISTS part_groups (
  group_id VARCHAR(50) NOT NULL,
  shop_id BIGINT NOT NULL,
  description VARCHAR(50) NOT NULL DEFAULT '',
  update_flag TINYINT NOT NULL DEFAULT 0,
  use_markup TINYINT NOT NULL DEFAULT 0,
  min1 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max1 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent1 DECIMAL(9,4) NOT NULL DEFAULT 0,
  min2 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max2 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent2 DECIMAL(9,4) NOT NULL DEFAULT 0,
  min3 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max3 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent3 DECIMAL(9,4) NOT NULL DEFAULT 0,
  min4 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max4 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent4 DECIMAL(9,4) NOT NULL DEFAULT 0,
  min5 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max5 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent5 DECIMAL(9,4) NOT NULL DEFAULT 0,
  b_price DECIMAL(9,4) NOT NULL DEFAULT 0,
  c_price DECIMAL(9,4) NOT NULL DEFAULT 0,
  d_price DECIMAL(9,4) NOT NULL DEFAULT 0,
  PRIMARY KEY (shop_id, group_id)
);
ALTER TABLE parts ADD COLUMN group_id VARCHAR(50) NULL;

CREATE TABLE IF NOT EXISTS part_usage (
  usage_id BIGINT NOT NULL AUTO_INCREMENT,
  shop_id BIGINT NOT NULL,
  part_id BIGINT NULL,
  part_number VARCHAR(50) NOT NULL DEFAULT '',
  early_year VARCHAR(50) NOT NULL DEFAULT '',
  late_year VARCHAR(50) NOT NULL DEFAULT '',
  make VARCHAR(50) NOT NULL DEFAULT '',
  model VARCHAR(50) NOT NULL DEFAULT '',
  comments VARCHAR(50) NOT NULL DEFAULT '',
  line_no BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (usage_id),
  INDEX idx_pu_part (part_id),
  INDEX idx_pu_make_model (shop_id, make, model),
  CONSTRAINT fk_pu_part FOREIGN KEY (part_id) REFERENCES parts (part_id)
);

CREATE TABLE IF NOT EXISTS labor_track_types (
  track_id VARCHAR(50) NOT NULL,
  shop_id BIGINT NOT NULL,
  description VARCHAR(50) NOT NULL DEFAULT '',
  account VARCHAR(50) NOT NULL DEFAULT '',
  labor_rate DECIMAL(19,4) NOT NULL DEFAULT 0,
  PRIMARY KEY (shop_id, track_id)
);
ALTER TABLE labor_codes ADD COLUMN track_id VARCHAR(50) NULL;
INSERT INTO shops(shop_id,name) VALUES (1,'My Shop');
INSERT INTO stock_locations(shop_id,code,description) VALUES (1,'MAIN','Main stock');
INSERT INTO ledger_accounts(shop_id,account_code,name,account_type) VALUES
(1,'1000','Checking','asset'),(1,'1040','Accounts receivable','asset'),
(1,'1060','Accounts payable','liability'),(1,'1200','Inventory','asset'),
(1,'2030','Sales tax payable','liability'),(1,'3010','Work order total','revenue'),
(1,'3020','Labor','revenue'),(1,'3060','Parts','revenue'),
(1,'5010','Parts cost','expense'),(1,'3070','Sublet','revenue'),
(1,'3080','Shop supplies','revenue'),(1,'3090','Discounts','revenue'),
(1,'5000','Purchases','expense');

CREATE TABLE work_order_charges (
  work_order_charge_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_order_id BIGINT NOT NULL REFERENCES work_orders(work_order_id),
  line_number INT NOT NULL,
  charge_kind VARCHAR(50) NOT NULL,
  description VARCHAR(500),
  amount DECIMAL(19,2) NOT NULL,
  taxable BOOLEAN NOT NULL,
  UNIQUE(work_order_id,line_number)
);

CREATE TABLE mdb_work_totals (
  work_order_id BIGINT PRIMARY KEY REFERENCES work_orders(work_order_id),
  labor DECIMAL(19,4), parts DECIMAL(19,4), sublet DECIMAL(19,4),
  shop_fee DECIMAL(19,4), discount DECIMAL(19,4), subtotal DECIMAL(19,4),
  tax DECIMAL(19,4), tax2 DECIMAL(19,4), total DECIMAL(19,4)
);
CREATE TABLE mdb_source (id INT PRIMARY KEY CHECK(id=1), original BLOB NOT NULL, sha256 VARCHAR(64) NOT NULL);
CREATE TABLE mdb_baseline (table_name VARCHAR(128) PRIMARY KEY, fingerprint VARCHAR(64) NOT NULL);
INSERT INTO schema_migrations(version) VALUES ('portable-v1');
