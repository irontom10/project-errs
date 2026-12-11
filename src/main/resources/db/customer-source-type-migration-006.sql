-- customer-source-type-migration-006.sql — legacy tblCustomers.TypeID /
-- SourceID (dropdown lists managed by frmCustomerTypes /
-- frmCustomerSource* under System -> System Utilities -> Edit Drop Down
-- Lists). 596/805 shop rows carry a TypeID (Ret 587, Charge 7, Com 1,
-- Who 1); SourceID names one customer (Catalog). Resolution maps:
-- TypeID -> tblCustomerTypes.TypeDesc, SourceID -> tblSourceofCustomer.
-- CustomerSourceReport (cust-source) consumes customer_source (the column
-- its code comments already anticipated).
ALTER TABLE customers
  ADD COLUMN customer_type VARCHAR(40) NULL,
  ADD COLUMN customer_source VARCHAR(64) NULL;