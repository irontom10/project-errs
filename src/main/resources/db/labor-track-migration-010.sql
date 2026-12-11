-- labor-track-migration-010.sql — legacy tblLaborTrackTypes (56 rows:
-- LaborTrackID, LaborDesc, Account, LaborRate) classify labor types
-- (tblLaborTypes.LaborTrackID -> tracks; legacy cboLaborTrackTypes
-- filter on frmLaborTypeList/frmLaborUpdate). ERRS counterpart:
-- Labor -> Labor Maintenance track manager data; labor_codes.track_id
-- free text (legacy tolerated empty/unresolved track refs). Imported
-- by tools/import_labor_track_types.py.
CREATE TABLE IF NOT EXISTS labor_track_types (
  track_id VARCHAR(50) NOT NULL,
  shop_id BIGINT NOT NULL,
  description VARCHAR(50) NOT NULL DEFAULT '',
  account VARCHAR(50) NOT NULL DEFAULT '',
  labor_rate DECIMAL(19,4) NOT NULL DEFAULT 0,
  PRIMARY KEY (shop_id, track_id)
);
ALTER TABLE labor_codes ADD COLUMN track_id VARCHAR(50) NULL;