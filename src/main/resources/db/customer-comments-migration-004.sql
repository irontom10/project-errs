-- customer-comments-migration-004.sql — legacy tblCustomers.InternalComments
-- (141/805 shop rows non-empty in the HIST snapshot). ERRS customer detail
-- edits it via the "Internal Comments" field (legacy frmInternalComments
-- dialog parity: customer-level internal notes, not financial data).
ALTER TABLE customers
  ADD COLUMN internal_comments TEXT NULL;