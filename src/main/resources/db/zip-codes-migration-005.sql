-- zip-codes-migration-005.sql — legacy tblZipCodes (141/146 non-empty rows
-- in the HIST snapshot): zip-code lookup used to autofill city/state on
-- address entry (legacy frmZipCodes / frmZipCodesSub under System ->
-- System Utilities -> Edit Drop Down Lists). Shop-scoped convenience data;
-- tools/import_zipcodes.py lands the HIST rows with external_record_links
-- traceability (entity_type 'zip_code').
CREATE TABLE IF NOT EXISTS zip_codes (
  zip_code_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  zip_code VARCHAR(20) NOT NULL,
  city VARCHAR(64) NOT NULL DEFAULT '',
  state VARCHAR(8) NOT NULL DEFAULT '',
  state_name VARCHAR(64) NOT NULL DEFAULT '',
  UNIQUE KEY uq_zipcodes_shop_zip (shop_id, zip_code)
);