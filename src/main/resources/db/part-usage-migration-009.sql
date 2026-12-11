-- part-usage-migration-009.sql — legacy tblPartsCatUsage (1361 rows):
-- parts applicability by vehicle make/model/year range (PartNumber,
-- EarlyYear, LateYear, Make, Model, Comments). Viewer form
-- frmPartsUsageSub (Parts module): make dropdown -> model dropdown ->
-- applicability lines. 1301 of 1358 non-empty PartNumbers resolve to
-- legacy tblParts.PartID (imported parts.part_id via link map); the
-- rest stay free text (legacy tolerated unresolved refs). Imported by
-- tools/import_part_cat_usage.py.
CREATE TABLE IF NOT EXISTS part_usage (
  usage_id BIGINT NOT NULL AUTO_INCREMENT,
  shop_id BIGINT NOT NULL,
  part_id BIGINT UNSIGNED NULL,
  part_number VARCHAR(50) NOT NULL DEFAULT '',
  early_year VARCHAR(50) NOT NULL DEFAULT '',
  late_year VARCHAR(50) NOT NULL DEFAULT '',
  make VARCHAR(50) NOT NULL DEFAULT '',
  model VARCHAR(50) NOT NULL DEFAULT '',
  comments VARCHAR(50) NOT NULL DEFAULT '',
  line_no BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (usage_id),
  KEY idx_pu_part (part_id),
  KEY idx_pu_make_model (shop_id, make, model),
  CONSTRAINT fk_pu_part FOREIGN KEY (part_id) REFERENCES parts (part_id)
);