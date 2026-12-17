-- 0022: banking lane tables (round 8 wave C — cash drawer / check
-- writer / banking parity).
--
-- Legacy evidence (kb corpus):
--  * tblCWBankAccounts (kb/03-db-schema-raw.sql:280-299) + frmBankAccounts
--    (corpus 9024-9158): bank account master with check-print identity
--    (ABA, account number), statement reconciliation anchors (Starting
--    Check Number, Last Bank Statement Date/Balance). 2 rows in the
--    shop MDB (kb/db-rowcounts.txt:18).
--  * tblCWTypeofAccount (:337, 24 rows) feeds the account-Type list
--    (frmPreferencesTypeofAccount maintenance).
--  * tblCWCheckWriter (:300-316) + frmCheckWriter/zCheck Register
--    (corpus 11541-11830): the manual check register ledger — Trans
--    Type Check/Deposit/Service Charge/Returned Check (kb/08 §8.2),
--    Cleared/Void/Print/Voucher flags. 4 stub rows in snap20, all
--    uncleared. kb/08 §8.2 [V]: no WO/AR/AP posting ever linked to
--    this table — an INDEPENDENT manual ledger, so ERRS posts no
--    journal rows from it (the engine journal stays the only money
--    path; deposits link to receipts whose journal entries the engine
--    already posted at receipt time).
--  * tblCWStub (runtime temp, 04-mde-objects.tsv:806; frmCWStubDetail
--    corpus 15026-15040: Trans ID + Description lines): legacy kept
--    stub lines in a temp table; ERRS persists them per transaction.
--  * tblCWPayees (:322, 2 rows): the check-writer payee list.
--  * tblCWPreferences (:327, 22 rows): check-print letterhead
--    (Company Name/Street/Suite/City State Zip/Phone) + Default Bank
--    Account Number (frmCheckPrintDialog letterhead, corpus ~11800).
--  * tblCashDraw (:189-192, 0 rows): per-day cash drawer beginning
--    balance (CashDate + Amount = "Opening Amount", frmCashDrawEdit
--    corpus 10948-11002). The runtime tblTempCashDrawTotals
--    (BeginBalance/Checks/Cash/Ending, corpus 11001/39876-39915) is
--    computed on the fly in ERRS from cash_drawer_days + the engine's
--    customer_payments tender rows — no temp tables.
--  * tblPRPayType (:858+, 11 rows): payroll pay types (frmPRPayType
--    "Payroll Pay Types", corpus 26798-26930). Out of the historical
--    import scope (kb/13:116); the maintenance surface lands here per
--    the round-8 wave-C blueprint. DefaultExpAcct is nullable in ERRS
--    (legacy NOT NULL; ERRS has no payroll consumer and a fabricated
--    reference would violate the no-invented-data rule) — validated
--    against ledger_accounts when provided.
--
-- Additive only (CREATE TABLE IF NOT EXISTS), no FKs (the migration
-- family convention), shop-scoped. Probe: bank_accounts.bank_account_id.

CREATE TABLE IF NOT EXISTS bank_accounts (
  bank_account_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  account_number VARCHAR(50) NOT NULL,
  account_type VARCHAR(50),
  bank_name VARCHAR(50) NOT NULL,
  aba_number VARCHAR(50),
  street VARCHAR(50),
  suite VARCHAR(50),
  city VARCHAR(50),
  state_province VARCHAR(50),
  zip_postal_code VARCHAR(50),
  country VARCHAR(50),
  contact_name VARCHAR(50),
  phone_number VARCHAR(50),
  fax_number VARCHAR(50),
  starting_check_number BIGINT,
  last_statement_date DATE,
  last_statement_balance DECIMAL(19,2),
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_bank_account_number (shop_id, account_number),
  INDEX idx_bank_account_shop (shop_id, bank_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS bank_account_types (
  type_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  type_name VARCHAR(50) NOT NULL,
  UNIQUE KEY uq_bank_account_type (shop_id, type_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS check_transactions (
  trans_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  bank_account_id BIGINT NOT NULL,
  trans_type VARCHAR(50) NOT NULL,
  check_number BIGINT NOT NULL DEFAULT 0,
  check_date DATE NOT NULL,
  payee VARCHAR(50),
  payment_amount DECIMAL(19,2) NOT NULL DEFAULT 0,
  deposit_amount DECIMAL(19,2) NOT NULL DEFAULT 0,
  memo VARCHAR(150),
  voucher VARCHAR(255),
  cleared BOOLEAN NOT NULL DEFAULT FALSE,
  voided BOOLEAN NOT NULL DEFAULT FALSE,
  printed BOOLEAN NOT NULL DEFAULT FALSE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT ck_check_trans_type CHECK (trans_type IN
    ('Check', 'Deposit', 'Service Charge', 'Returned Check')),
  CONSTRAINT ck_check_number CHECK (check_number >= 0),
  CONSTRAINT ck_check_payment CHECK (payment_amount >= 0),
  CONSTRAINT ck_check_deposit CHECK (deposit_amount >= 0),
  INDEX idx_check_trans_account (shop_id, bank_account_id, check_date),
  INDEX idx_check_trans_number (shop_id, bank_account_id, check_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS check_stub_lines (
  stub_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  trans_id BIGINT NOT NULL,
  line_no INT NOT NULL,
  description VARCHAR(255) NOT NULL,
  INDEX idx_check_stub_trans (shop_id, trans_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS check_payees (
  payee_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  payee_name VARCHAR(50) NOT NULL,
  UNIQUE KEY uq_check_payee (shop_id, payee_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS check_writer_prefs (
  prefs_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  company_name VARCHAR(50),
  street VARCHAR(50),
  suite VARCHAR(50),
  city_state_zip VARCHAR(50),
  phone_number VARCHAR(50),
  default_bank_account_number VARCHAR(50),
  UNIQUE KEY uq_check_writer_prefs (shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS cash_drawer_days (
  drawer_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  cash_date DATE NOT NULL,
  beginning_balance DECIMAL(19,2) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_cash_drawer_day (shop_id, cash_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Deposit -> receipt links: a bank deposit (check_transactions
-- trans_type='Deposit') consolidates customer receipts; the engine
-- already posted those receipts to the GL at receipt time
-- (customer_payment journal entries), so the link is traceability,
-- never a second posting (kb/08 §8.2 [V]: the legacy register carried
-- no GL linkage).
CREATE TABLE IF NOT EXISTS deposit_links (
  link_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  trans_id BIGINT NOT NULL,
  customer_payment_id BIGINT NOT NULL,
  linked_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_deposit_link (shop_id, trans_id, customer_payment_id),
  INDEX idx_deposit_link_payment (shop_id, customer_payment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS pay_types (
  pay_type_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  pay_desc VARCHAR(20) NOT NULL,
  short_name VARCHAR(8),
  frequency BIGINT,
  hours_per_unit DOUBLE,
  sys_pay_type INT,
  w2_box_code INT,
  ot_enabled BOOLEAN NOT NULL DEFAULT FALSE,
  ot_quantity DOUBLE,
  ot_rate DOUBLE,
  ot_pay_type_id BIGINT,
  default_exp_acct BIGINT,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_pay_type_desc (shop_id, pay_desc),
  INDEX idx_pay_type_shop (shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
