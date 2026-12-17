-- 0024: employee legacy parity columns (fx-employee-parity).
--
-- Legacy evidence (vm research copy autosdata_20260129_044001.mdb,
-- jackcess census + kb corpus):
--  * tblEmployees (14 snap20 rows) carries 29 columns; the ERRS
--    employees table carried only employee_code/first/last/email/
--    phone/hire/termination/active. The frmEmployees detail capture
--    (employee-detail-form-legacy.png) shows Pay Type combo, Pay,
--    Supervisor, Name (incl. middlename), Address, City/ST/Zip,
--    Home/Office Phone, SSN #, Male, Active, Birth/Hire/Term dates,
--    Last/Next Review, Emerg Notify, Current Status, Comments; the
--    Employee List capture (employee-list-legacy.png) shows Employee
--    ID, Name (incl. middlename), Supervisor, Address, City/ST/Zip.
--    Corpus control names (txtPay, txtSupervisor, txtFirstname,
--    txtMiddlename, txtLastname, txtAddr1, txtAddr2, txtCity,
--    txtState, txtZip, txtHomePhone, txtOfficePhone, txtSSN...) and
--    the Pay Type combo source (~sq_cfrmEmployees~sq_ccboPayTypeID,
--    corpus:15540: tblPRPayType.PayTypeID/PayDesc ORDER BY PayDesc).
--  * tblPRPayType (11 snap20 rows: Salary, Hourly, Safety Bonus,
--    Advance on Pay, PShare Admin Quarter, Business Exp. Reimb.,
--    Hourly Overtime Pay, Workman's Comp, Sales Commissions,
--    Piece-rate Pay, Cash) is the pay-type master; ERRS pay_types
--    (migration 0022) mirrors it 1:1 but was NEVER imported (0 rows
--    through every re-import), so the Pay Type dropdown had no
--    source. The import carries it (net.errs.portable.AutosImport
--    payTypes -> pay_types) and employees.pay_type_id resolves
--    through it.
--
-- Left in source (documented gaps, not form fields): SearchKey
-- (computed search helper), EEOClass, Officephone/fax and
-- Officephone/data (the form carries one Office Phone), country, and
-- tblPRPayType.OTPayTypeID/DefaultExpAcct (legacy id spaces — a
-- PayTypeID / a GL account — that the ERRS columns cannot reuse).
--
-- employees is a portable-v1 baseline table: the H2 store bakes the
-- new columns into the baseline (the effect probe then records 0024
-- without re-running, the 0023 pattern); errs_db_2 gains them for
-- real through these ALTERs. One column per ALTER (H2 2.x grammar).
-- pay_type_id is a plain BIGINT because the MySQL target
-- pay_types.pay_type_id is signed (errno 150 exact type match; the
-- 0023 UNSIGNED note applies only to unsigned employees.employee_id).
-- The portable baseline carries the column WITHOUT the foreign key:
-- pay_types is created by migration 0022 AFTER the H2 baseline, so
-- the constraint cannot be baked in-script; the ALTER-side FK keeps
-- the MySQL deployments referentially intact.
ALTER TABLE employees ADD COLUMN middle_name VARCHAR(20) NULL;
ALTER TABLE employees ADD COLUMN supervisor VARCHAR(100) NULL;
ALTER TABLE employees ADD COLUMN address_line1 VARCHAR(80) NULL;
ALTER TABLE employees ADD COLUMN address_line2 VARCHAR(80) NULL;
ALTER TABLE employees ADD COLUMN city VARCHAR(50) NULL;
ALTER TABLE employees ADD COLUMN state VARCHAR(10) NULL;
ALTER TABLE employees ADD COLUMN zip VARCHAR(20) NULL;
ALTER TABLE employees ADD COLUMN home_phone VARCHAR(40) NULL;
ALTER TABLE employees ADD COLUMN pay_type_id BIGINT NULL;
ALTER TABLE employees ADD COLUMN pay DECIMAL(19,4) NULL;
ALTER TABLE employees ADD COLUMN ssn VARCHAR(18) NULL;
ALTER TABLE employees ADD COLUMN birth_date DATE NULL;
ALTER TABLE employees ADD COLUMN last_review DATE NULL;
ALTER TABLE employees ADD COLUMN next_review DATE NULL;
ALTER TABLE employees ADD COLUMN emerg_notify VARCHAR(200) NULL;
ALTER TABLE employees ADD COLUMN current_status VARCHAR(16) NULL;
ALTER TABLE employees ADD COLUMN comments TEXT NULL;
ALTER TABLE employees ADD COLUMN sex_male BOOLEAN NULL;
ALTER TABLE employees ADD CONSTRAINT fk_employee_pay_type
  FOREIGN KEY (pay_type_id) REFERENCES pay_types(pay_type_id);