-- fx-fix-fixture-hygiene: one-shot historical fixture sweep.
--
-- Deletes ONLY test-run-planted residue left before the TestEnv-level
-- cleanup landed. Every predicate was verified against the current
-- schema and never matches an imported row (legacy names Frito-Lay /
-- Celadon / A-1 Brantley ...; imported vendors keep legacy numeric
-- codes; imported parts/employees keep their legacy shapes). Run under
-- /tmp/errs-tests.lock so no parallel lane is mid-test.
--
-- Mirrors TestEnv.deleteShopFixtures / deleteCustomerFixtures /
-- deleteVendorFixtures / deletePartFixtures, set-based via temp
-- tables. Children before parents; idempotent (re-run deletes 0).

START TRANSACTION;

DROP TABLE IF EXISTS hyg_shops;
CREATE TABLE hyg_shops AS
  SELECT shop_id FROM shops
  WHERE name LIKE 'TEST SHOP %' OR name LIKE 'TEST SHOP2 %'
     OR name LIKE 'TEST HOLDER %' OR name LIKE 'HYG-%';

DROP TABLE IF EXISTS hyg_cust;
CREATE TABLE hyg_cust AS
  SELECT customer_id FROM customers
  WHERE company_name LIKE 'TEST %' OR company_name LIKE 'LEAK%'
     OR company_name LIKE 'NAV %' OR company_name LIKE 'ZZZ%'
     OR company_name LIKE 'ENGINE TEST CUSTOMER %'
     OR company_name LIKE 'Grid Appt Cust %'
     OR company_name LIKE 'WO TEST %' OR company_name LIKE 'EST TEST %'
     OR company_name LIKE 'ACC TEST %' OR company_name LIKE 'ARFORM %'
     OR company_name LIKE 'ARBOUND%' OR company_name LIKE 'R2SWEEP-%'
     OR company_name LIKE 'Kind Test Business %'
     OR company_name LIKE 'CLOSED%'
     OR company_name LIKE 'HYG-%'
     OR (company_name IS NULL AND first_name IS NULL
         AND last_name IN ('Addr', 'ApiCustomer'))
     OR (company_name IS NULL AND first_name IN ('Profit', 'Op', 'Cy'))
     OR first_name LIKE 'R8SD%';

DROP TABLE IF EXISTS hyg_vendor;
CREATE TABLE hyg_vendor AS
  SELECT vendor_id FROM vendors
  WHERE vendor_code LIKE 'VEND-%' OR vendor_code LIKE 'LEAKV-%';

DROP TABLE IF EXISTS hyg_parts;
CREATE TABLE hyg_parts AS
  SELECT part_id FROM parts
  WHERE part_number LIKE 'PSTOCK-%' OR part_number LIKE 'PNSTOCK-%'
     OR part_number LIKE 'POLD-%' OR part_number LIKE 'GRID-%'
     OR part_number LIKE 'PKIT-%' OR part_number LIKE 'PCOMP-%'
     OR part_number LIKE 'PAGE-%';

DROP TABLE IF EXISTS hyg_emps;
CREATE TABLE hyg_emps AS
  SELECT employee_id FROM employees
  WHERE (first_name = 'Test' AND last_name IN ('Employee', 'Tech'))
     OR (first_name = 'W' AND last_name IN ('One', 'Two'));

DROP TABLE IF EXISTS hyg_assets;
CREATE TABLE hyg_assets AS
  SELECT asset_id FROM assets
  WHERE unit_number LIKE 'TUNIT%' OR unit_number LIKE 'NAV-V%'
     OR vin LIKE 'TESTVIN%' OR manufacturer = 'Test Make';

-- 1. Journal lines/entries sourced from fixture WOs, payments, bills
--    (fixture-customer and fixture-vendor scoped; reversal children of
--    fixture entries go first — fk_journal_reverses).
DELETE jl FROM journal_lines jl
  JOIN journal_entries je ON je.journal_entry_id = jl.journal_entry_id
 WHERE je.source_reference IN (SELECT work_order_number FROM work_orders
         WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
    OR je.source_reference IN (SELECT CONCAT('PAYMENT-', reference)
         FROM customer_payments
         WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
    OR je.source_reference IN (SELECT CONCAT('BILL-', vendor_bill_id)
         FROM vendor_bills
         WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor))
    OR je.source_reference IN (SELECT CONCAT('VENDOR-PAYMENT-', reference)
         FROM vendor_payments
         WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor))
    OR je.reverses_journal_entry_id IN (
       SELECT journal_entry_id FROM journal_entries
        WHERE source_reference IN (SELECT work_order_number FROM work_orders
              WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
           OR source_reference IN (SELECT CONCAT('PAYMENT-', reference)
              FROM customer_payments
              WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
           OR source_reference IN (SELECT CONCAT('BILL-', vendor_bill_id)
              FROM vendor_bills
              WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor))
           OR source_reference IN (SELECT CONCAT('VENDOR-PAYMENT-', reference)
              FROM vendor_payments
              WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor)));

DELETE FROM journal_entries WHERE reverses_journal_entry_id IN (
  SELECT journal_entry_id FROM (
    SELECT journal_entry_id FROM journal_entries
     WHERE source_reference IN (SELECT work_order_number FROM work_orders
           WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
        OR source_reference IN (SELECT CONCAT('PAYMENT-', reference)
           FROM customer_payments
           WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
        OR source_reference IN (SELECT CONCAT('BILL-', vendor_bill_id)
           FROM vendor_bills
           WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor))
        OR source_reference IN (SELECT CONCAT('VENDOR-PAYMENT-', reference)
           FROM vendor_payments
           WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor))) AS fx);

DELETE FROM journal_entries
 WHERE source_reference IN (SELECT work_order_number FROM work_orders
       WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
    OR source_reference IN (SELECT CONCAT('PAYMENT-', reference)
       FROM customer_payments
       WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
    OR source_reference IN (SELECT CONCAT('BILL-', vendor_bill_id)
       FROM vendor_bills
       WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor))
    OR source_reference IN (SELECT CONCAT('VENDOR-PAYMENT-', reference)
       FROM vendor_payments
       WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor));

-- 2. Shop closure (fixture shops): children before parents, mirroring
--    TestEnv.shopFixtureDeletes.
DELETE FROM time_entries
 WHERE work_order_id IN (SELECT work_order_id FROM work_orders
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops))
    OR work_order_labor_id IN (SELECT work_order_labor_id
       FROM work_order_labor WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops)));
DELETE FROM inspection_results WHERE inspection_id IN (
  SELECT inspection_id FROM inspections WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops)));
DELETE FROM inspections WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM invoice_lines
 WHERE invoice_id IN (SELECT invoice_id FROM invoices
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops))
    OR source_work_order_part_id IN (SELECT work_order_part_id
       FROM work_order_parts WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops)))
    OR source_work_order_labor_id IN (SELECT work_order_labor_id
       FROM work_order_labor WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops)))
    OR source_work_order_sublet_id IN (SELECT sublet_id
       FROM work_order_sublets WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops)));
DELETE FROM inventory_movements
 WHERE stock_location_id IN (SELECT stock_location_id
       FROM stock_locations
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops))
    OR work_order_part_id IN (SELECT work_order_part_id
       FROM work_order_parts WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops)))
    OR purchase_order_line_id IN (SELECT purchase_order_line_id
       FROM purchase_order_lines WHERE purchase_order_id IN (
       SELECT purchase_order_id FROM purchase_orders
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops)));
DELETE FROM work_order_parts WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM work_order_labor WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM work_order_sublets WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM work_order_charges WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM work_order_authorizations WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM estimate_lines WHERE estimate_id IN (
  SELECT estimate_id FROM estimates
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM customer_payment_allocations
 WHERE customer_payment_id IN (SELECT customer_payment_id
       FROM customer_payments
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops))
    OR invoice_id IN (SELECT invoice_id FROM invoices
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM vendor_bill_lines
 WHERE vendor_bill_id IN (SELECT vendor_bill_id FROM vendor_bills
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops))
    OR purchase_order_line_id IN (SELECT purchase_order_line_id
       FROM purchase_order_lines WHERE purchase_order_id IN (
       SELECT purchase_order_id FROM purchase_orders
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops)));
DELETE FROM purchase_order_lines WHERE purchase_order_id IN (
  SELECT purchase_order_id FROM purchase_orders
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM vendor_payment_allocations
 WHERE vendor_bill_id IN (SELECT vendor_bill_id FROM vendor_bills
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops))
    OR vendor_payment_id IN (SELECT vendor_payment_id
       FROM vendor_payments
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM customer_payments WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM invoices WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM work_orders WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM estimates WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM vendor_payments WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM vendor_bills WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM purchase_orders WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM appointments WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM maintenance_reminders WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM maintenance_plans WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM journal_lines WHERE journal_entry_id IN (
  SELECT journal_entry_id FROM journal_entries
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops)
     OR reverses_journal_entry_id IN (
       SELECT journal_entry_id FROM (
         SELECT journal_entry_id FROM journal_entries
         WHERE shop_id IN (SELECT shop_id FROM hyg_shops)) AS fx2));
DELETE FROM journal_entries WHERE reverses_journal_entry_id IN (
  SELECT journal_entry_id FROM (
    SELECT journal_entry_id FROM journal_entries
    WHERE shop_id IN (SELECT shop_id FROM hyg_shops)) AS fx3);
DELETE FROM journal_entries
 WHERE shop_id IN (SELECT shop_id FROM hyg_shops)
   AND reverses_journal_entry_id IS NOT NULL;
DELETE FROM journal_entries WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM ledger_accounts WHERE parent_account_id IN (
  SELECT ledger_account_id FROM (
    SELECT ledger_account_id FROM ledger_accounts
    WHERE shop_id IN (SELECT shop_id FROM hyg_shops)) AS fx4);
DELETE FROM ledger_accounts
 WHERE shop_id IN (SELECT shop_id FROM hyg_shops)
   AND parent_account_id IS NOT NULL;
DELETE FROM ledger_accounts WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM errs_audit_events WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM audit_events WHERE actor_user_id IN (
  SELECT user_id FROM shop_users
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM shop_user_permissions WHERE user_id IN (
  SELECT user_id FROM shop_users
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM user_group_permissions WHERE group_id IN (
  SELECT group_id FROM user_groups
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM user_group_members
 WHERE group_id IN (SELECT group_id FROM user_groups
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops))
    OR user_id IN (SELECT user_id FROM shop_users
       WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM user_groups WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM shop_users WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM part_usage WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM labor_prices WHERE price_level_id IN (
  SELECT price_level_id FROM price_levels
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM part_prices WHERE price_level_id IN (
  SELECT price_level_id FROM price_levels
  WHERE shop_id IN (SELECT shop_id FROM hyg_shops));
DELETE FROM price_levels WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM attachments WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM shop_preferences WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM starting_numbers WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM screen_sorts WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM export_marks WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM internal_reminders WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM customer_contract_prices WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM customer_pricing WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM pricing_decisions WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM pricing_levels WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM pricing_matrix_tiers WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM labor_track_types WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM part_groups WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM pay_types WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM bank_accounts WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM bank_account_types WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM check_payees WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM check_stub_lines WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM check_transactions WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM check_writer_prefs WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM cash_drawer_days WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM deposit_links WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM zip_codes WHERE shop_id IN (SELECT shop_id FROM hyg_shops);
DELETE FROM vehicle_makes WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM vehicle_models WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM vehicle_engines WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM vehicle_transmissions WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);
DELETE FROM stock_locations WHERE shop_id IN
  (SELECT shop_id FROM hyg_shops);

-- 3. Fixture-customer dependents on the SHARED shop 363 (the
--    identifier-leak / AR / WO fixture classes plant there): children
--    before parents, mirroring TestEnv.customerFixtureDeletes.
DELETE FROM customer_payment_allocations
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust)
    OR invoice_id IN (SELECT invoice_id FROM invoices
        WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
    OR customer_payment_id IN (SELECT customer_payment_id
        FROM customer_payments
        WHERE customer_id IN (SELECT customer_id FROM hyg_cust));
DELETE FROM customer_payments
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM invoice_lines
 WHERE invoice_id IN (SELECT invoice_id FROM invoices
       WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
    OR source_work_order_part_id IN (SELECT work_order_part_id
       FROM work_order_parts WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE customer_id IN (SELECT customer_id FROM hyg_cust)))
    OR source_work_order_labor_id IN (SELECT work_order_labor_id
       FROM work_order_labor WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE customer_id IN (SELECT customer_id FROM hyg_cust)))
    OR source_work_order_sublet_id IN (SELECT sublet_id
       FROM work_order_sublets WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE customer_id IN (SELECT customer_id FROM hyg_cust)));
DELETE FROM invoices
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM time_entries
 WHERE work_order_id IN (SELECT work_order_id FROM work_orders
       WHERE customer_id IN (SELECT customer_id FROM hyg_cust))
    OR work_order_labor_id IN (SELECT work_order_labor_id
       FROM work_order_labor WHERE work_order_id IN (
       SELECT work_order_id FROM work_orders
       WHERE customer_id IN (SELECT customer_id FROM hyg_cust)));
DELETE FROM inspection_results WHERE inspection_id IN (
  SELECT inspection_id FROM inspections WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust)));
DELETE FROM inspections WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust));
DELETE FROM inventory_movements WHERE work_order_part_id IN (
  SELECT work_order_part_id FROM work_order_parts WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust)));
DELETE FROM work_order_parts WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust));
DELETE FROM work_order_labor WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust));
DELETE FROM work_order_sublets WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust));
DELETE FROM work_order_charges WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust));
DELETE FROM work_order_authorizations WHERE work_order_id IN (
  SELECT work_order_id FROM work_orders
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust));
DELETE FROM work_orders
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM estimate_lines WHERE estimate_id IN (
  SELECT estimate_id FROM estimates
  WHERE customer_id IN (SELECT customer_id FROM hyg_cust));
DELETE FROM estimates
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM appointments
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM maintenance_reminders
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM customer_addresses
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM customer_contacts
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM customer_alts
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);
DELETE FROM asset_customer_links
 WHERE customer_id IN (SELECT customer_id FROM hyg_cust);

-- 4. Fixture-vendor closure (LEAKV vendors; their bills/payments/POs
--    live on shop 363).
DELETE FROM vendor_payment_allocations
 WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor)
    OR vendor_bill_id IN (SELECT vendor_bill_id FROM vendor_bills
        WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor))
    OR vendor_payment_id IN (SELECT vendor_payment_id
        FROM vendor_payments
        WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor));
DELETE FROM vendor_bill_lines
 WHERE vendor_bill_id IN (SELECT vendor_bill_id FROM vendor_bills
       WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor))
    OR purchase_order_line_id IN (SELECT purchase_order_line_id
       FROM purchase_order_lines WHERE purchase_order_id IN (
       SELECT purchase_order_id FROM purchase_orders
       WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor)));
DELETE FROM vendor_payments
 WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor);
DELETE FROM vendor_bills
 WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor);
DELETE FROM purchase_order_lines WHERE purchase_order_id IN (
  SELECT purchase_order_id FROM purchase_orders
  WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor));
DELETE FROM purchase_orders
 WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor);
DELETE FROM vendor_parts
 WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor)
    OR part_id IN (SELECT part_id FROM parts
        WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor));
DELETE FROM work_order_parts
 WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor);
DELETE FROM work_order_sublets
 WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor);

-- 5. Fixture-part closure (TestEnv PSTOCK/PNSTOCK, POLD, GRID/PKIT/
--    PCOMP/PAGE catalog parts).
DELETE FROM part_kit_components WHERE kit_part_id IN
  (SELECT part_id FROM hyg_parts);
DELETE FROM part_kit_components WHERE component_part_id IN
  (SELECT part_id FROM hyg_parts);
DELETE FROM part_aliases WHERE part_id IN (SELECT part_id FROM hyg_parts);
DELETE FROM part_prices WHERE part_id IN (SELECT part_id FROM hyg_parts);
DELETE FROM part_usage WHERE part_id IN (SELECT part_id FROM hyg_parts);
DELETE FROM canned_job_lines WHERE part_id IN
  (SELECT part_id FROM hyg_parts);
DELETE FROM inventory_movements WHERE part_id IN
  (SELECT part_id FROM hyg_parts);
DELETE FROM vendor_parts WHERE part_id IN (SELECT part_id FROM hyg_parts);
DELETE FROM work_order_parts WHERE part_id IN
  (SELECT part_id FROM hyg_parts);
DELETE FROM estimate_lines WHERE part_id IN
  (SELECT part_id FROM hyg_parts);
DELETE FROM purchase_order_lines WHERE part_id IN
  (SELECT part_id FROM hyg_parts);
DELETE FROM vendor_bill_lines WHERE part_id IN
  (SELECT part_id FROM hyg_parts);

-- 6. Global reference fixtures: labor codes, employees, vehicles/
--    assets. part_categories is deleted in section 7 AFTER the
--    fixture parts (parts.category_id -> part_categories,
--    fk_parts_category; every part in a fixture category is itself a
--    fixture part — verified).
DELETE FROM canned_job_lines WHERE labor_code_id IN (
  SELECT labor_code_id FROM labor_codes
  WHERE code LIKE 'TLAB%' OR code LIKE 'TVLAB%');
DELETE FROM labor_prices WHERE labor_code_id IN (
  SELECT labor_code_id FROM labor_codes
  WHERE code LIKE 'TLAB%' OR code LIKE 'TVLAB%');
-- Detach stragglers on retained shops (fixture-shop rows are already
-- gone via section 2); labor_code_id is nullable.
UPDATE work_order_labor SET labor_code_id = NULL
 WHERE labor_code_id IN (SELECT labor_code_id FROM labor_codes
   WHERE code LIKE 'TLAB%' OR code LIKE 'TVLAB%');
UPDATE estimate_lines SET labor_code_id = NULL
 WHERE labor_code_id IN (SELECT labor_code_id FROM labor_codes
   WHERE code LIKE 'TLAB%' OR code LIKE 'TVLAB%');
DELETE FROM labor_codes
 WHERE code LIKE 'TLAB%' OR code LIKE 'TVLAB%';

-- Employees: detach nullable references first (work_order_labor rows
-- on the shared shop keep their lines, only the assignment goes);
-- time_entries.employee_id is NOT NULL — those rows are test rows.
UPDATE work_orders SET assigned_employee_id = NULL
 WHERE assigned_employee_id IN (SELECT employee_id FROM hyg_emps);
UPDATE work_order_labor SET employee_id = NULL
 WHERE employee_id IN (SELECT employee_id FROM hyg_emps);
UPDATE work_order_parts SET employee_id = NULL
 WHERE employee_id IN (SELECT employee_id FROM hyg_emps);
UPDATE appointments SET assigned_employee_id = NULL
 WHERE assigned_employee_id IN (SELECT employee_id FROM hyg_emps);
UPDATE inspections SET employee_id = NULL
 WHERE employee_id IN (SELECT employee_id FROM hyg_emps);
UPDATE shop_users SET employee_id = NULL
 WHERE employee_id IN (SELECT employee_id FROM hyg_emps);
DELETE FROM time_entries WHERE employee_id IN
  (SELECT employee_id FROM hyg_emps);
DELETE FROM employees WHERE employee_id IN
  (SELECT employee_id FROM hyg_emps);

-- Assets: detach nullable refs; inspections/maintenance_reminders
-- .asset_id is NOT NULL — fixture-shop rows are gone via section 2,
-- any straggler is a test row.
DELETE FROM asset_customer_links WHERE asset_id IN
  (SELECT asset_id FROM hyg_assets);
UPDATE work_orders SET asset_id = NULL
 WHERE asset_id IN (SELECT asset_id FROM hyg_assets);
UPDATE estimates SET asset_id = NULL
 WHERE asset_id IN (SELECT asset_id FROM hyg_assets);
UPDATE appointments SET asset_id = NULL
 WHERE asset_id IN (SELECT asset_id FROM hyg_assets);
DELETE FROM inspections WHERE asset_id IN
  (SELECT asset_id FROM hyg_assets);
DELETE FROM maintenance_reminders WHERE asset_id IN
  (SELECT asset_id FROM hyg_assets);
DELETE FROM assets WHERE asset_id IN (SELECT asset_id FROM hyg_assets);

-- 7. Fixture rows themselves (parents last).
DELETE FROM customers WHERE customer_id IN
  (SELECT customer_id FROM hyg_cust);
DELETE FROM vendors WHERE vendor_id IN (SELECT vendor_id FROM hyg_vendor);
DELETE FROM parts WHERE part_id IN (SELECT part_id FROM hyg_parts);
-- part_categories after parts (fk_parts_category); markup tiers
-- reference the categories too (fk_markup_category).
DELETE FROM markup_tiers WHERE category_id IN (
  SELECT category_id FROM part_categories
  WHERE category_code LIKE 'PR-%' OR category_code LIKE 'TCAT-%');
DELETE FROM part_categories WHERE category_code LIKE 'PR-%'
   OR category_code LIKE 'TCAT-%';
DELETE FROM shops WHERE shop_id IN (SELECT shop_id FROM hyg_shops);

DROP TABLE hyg_shops;
DROP TABLE hyg_cust;
DROP TABLE hyg_vendor;
DROP TABLE hyg_parts;
DROP TABLE hyg_emps;
DROP TABLE hyg_assets;

COMMIT;