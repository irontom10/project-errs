-- 0023: employee commission flags (frmCOMPartsLabor) + alternate
-- customer contacts (frmCustomerAltSub) — round 8 wave G migration
-- lane.
--
-- Legacy evidence (kb corpus):
--  * tblWOLabor.LComp/LCompDate (kb/03-db-schema-raw.sql:1156-1157)
--    and tblWOParts.PComp/PCompDate (:1197-1198): the commission
--    flags. qryEmpComLabor (kb/05-query-sql.sql:433) filters
--    "LComp=-1 AND LCompDate Between txtEmpSumFrom And txtEmpSumTo";
--    qryEmpComParts (:434) filters "PComp=-1" and totals
--    currencytozero(Price*Quantity) AS PTotal. Both attribute the
--    employee through the LINE-LEVEL EmployeeID (tblWOParts.EmployeeID
--    — 1230 snap20 rows; tools/import_history.py documents
--    "line-level EmployeeID on parts — no ERRS column"). The per-line
--    entry controls are chkLComp/txtLCompDate and chkPComp/
--    txtPCompDate (corpus 20218-20223, 24762-24767). snap20 census:
--    tblWOLabor 19688 rows / 0 LComp; tblWOParts 35674 rows / 1 PComp
--    (WorkOrderPartID 25020, LCompDate 2007-05-07).
--  * tblCustomersAlt (kb/03-db-schema-raw.sql:263-272; 2 snap20 rows:
--    AltCustomerID, CustomerID, VehicleID, CompanyName,
--    ContactLastName, ContactFirstName, PhoneNumber): alternate
--    customer contacts keyed by CustomerID. qryCustomersAltCustomer +
--    ~sq_cfrmCustomerAltSub (corpus 3306-3307, 13145) join it to
--    tblCustomers for the alternate-contact datasheet (alt Company
--    Name / Name / PhoneNumber over the primary Address/CSZ/
--    WorkPhone). kb/13:116 excluded the table from the history import;
--    the round-8 wave G lane owns the decision and lands the mapping
--    here (net.errs.portable.AutosImport tblCustomersAlt ->
--    customer_alts) plus the customer-detail variant surface.
--
-- work_order_labor/work_order_parts are portable-v1 baseline tables:
-- the H2 store bakes the new columns into the baseline (the effect
-- probe then records 0023 without re-running, the 0017 pattern);
-- errs_db_2 gains them for real through these ALTERs. One column per
-- ALTER (H2 2.x grammar; H2GridSqlCompatTest proves the file against a
-- pre-0023 shape). customer_alts follows the customer_contacts child
-- pattern (FK to customers, no shop_id — customers are global, the
-- variant hangs off the customer like contacts/addresses do). The FK
-- columns are BIGINT UNSIGNED on the migration side because the legacy
-- raw schema keys (employees.employee_id, customers.customer_id) are
-- unsigned there and MariaDB requires an exact type match for FKs
-- (errno 150); H2 MODE=MySQL accepts UNSIGNED and ignores the
-- signedness, so the same file converges both ways. vehicle_id stays
-- a plain column (optional legacy reference; the importer maps it
-- through ref() so integrity is maintained, and assets is not a
-- 0023-owned table).

ALTER TABLE work_order_labor
  ADD COLUMN lcomp BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE work_order_labor
  ADD COLUMN lcomp_date DATETIME(6) NULL;
ALTER TABLE work_order_parts
  ADD COLUMN pcomp BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE work_order_parts
  ADD COLUMN pcomp_date DATETIME(6) NULL;
ALTER TABLE work_order_parts
  ADD COLUMN employee_id BIGINT UNSIGNED NULL;
ALTER TABLE work_order_parts
  ADD CONSTRAINT fk_wo_part_employee FOREIGN KEY (employee_id)
  REFERENCES employees(employee_id);

CREATE TABLE IF NOT EXISTS customer_alts (
  alt_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  customer_id BIGINT UNSIGNED NOT NULL,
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;