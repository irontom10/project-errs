-- vehicle-catalog-migration-007.sql — legacy dropdown-list catalogs
-- maintained under System -> System Utilities -> Edit Drop Down Lists
-- (frmMakeList / frmVehicleAddModelToList / frmVehicleEngSub /
-- frmVehicleTransSub): tblMakes (228), tblModels (576, MakeID fk),
-- tblEngines (146), tblVehicleTrans (29). Shop-scoped reference data;
-- tools/import_vehicle_catalog.py lands the HIST rows with
-- external_record_links traceability. NOTE: legacy asset make/model/
-- engine/transmission values are free text and often do not match the
-- catalog picklists (verified against errs_db_2 assets) — vehicle entry
-- stays free-text; the catalogs are managed reference data (kb/13 delta).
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
  KEY idx_vehicle_models_make (make_id)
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