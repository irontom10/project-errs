-- 0020: system / interchange lane tables (round 8).
--
-- Legacy evidence (kb corpus):
--  * frmQBExport / frmQBUnckeck / frmPeachExport / frmPAWExport: the
--    export's ONLY database write is tblWorkorders.SentToQB /
--    [SentToPeach] (kb/07-vm-lab QB export live-verified snap12->13;
--    kb/08 §7). The per-slot SentToQB1-6 / QB1-6 columns are dead
--    fields in the historical population [V] and are NOT modelled.
--    export_marks reproduces the per-WO, per-system flag with an audit
--    trail (exported/undone stamps) instead of a bare boolean, so the
--    frmQBUnckeck undo is auditable.
--  * frmAttachmentManagerOneFile ("EZ Attachment Manager", corpus
--    8897-8911/78010-79199): attach records to a data file, list
--    current attachments. ERRS stores the bytes on local disk (the
--    legacy file itself never enters the database) and keeps the
--    metadata + integrity hash here.
--  * frmSecSettings/Sub (qrySecEditItems: ItemText + Access Yes/No per
--    user, corpus 28855-28935) and frmAddGroups: legacy has no group
--    table (kb/15 frmAddGroups row); groups extend shop_users +
--    shop_user_permissions with group-level module/item rows.
--  * frmScreenSorts (~sq_cfrmScreenSorts over tblMCISortFields:
--    FieldName/FormNumber/DisplayName, corpus 2213/444): per-form sort
--    preference; ERRS persists it per user and grid.
--  * frmStartWONumber / tblStartingNumbers (kb/03-db-schema-raw.sql
--    :1016 NumberID/Workorders/Estimates/Vehicles/Employees/
--    Customers/QQNumbers/OCSales): document numbering setup.
--
-- Additive only (CREATE TABLE IF NOT EXISTS), no FKs (the migration
-- family convention), shop-scoped. Probe: export_marks.mark_id.

CREATE TABLE IF NOT EXISTS export_marks (
  mark_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  work_order_id BIGINT NOT NULL,
  system_code VARCHAR(10) NOT NULL,
  exported_at DATETIME(6) NOT NULL,
  exported_by BIGINT,
  undone_at DATETIME(6),
  undone_by BIGINT,
  UNIQUE KEY uq_export_mark (shop_id, work_order_id, system_code),
  INDEX idx_export_mark_shop (shop_id, system_code, exported_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS attachments (
  attachment_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  entity_type VARCHAR(30) NOT NULL,
  entity_id BIGINT NOT NULL,
  file_name VARCHAR(255) NOT NULL,
  content_type VARCHAR(100) NOT NULL,
  size_bytes BIGINT NOT NULL,
  sha256 CHAR(64) NOT NULL,
  storage_name VARCHAR(120) NOT NULL,
  uploaded_by BIGINT,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX idx_attachment_entity (shop_id, entity_type, entity_id),
  INDEX idx_attachment_shop (shop_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_groups (
  group_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  group_name VARCHAR(80) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_user_group_name (shop_id, group_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_group_members (
  group_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  added_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (group_id, user_id),
  INDEX ugm_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_group_permissions (
  group_id BIGINT NOT NULL,
  module_key VARCHAR(120) NOT NULL,
  allowed TINYINT(1) NOT NULL DEFAULT 0,
  PRIMARY KEY (group_id, module_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS screen_sorts (
  sort_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  grid_key VARCHAR(60) NOT NULL,
  field_key VARCHAR(60) NOT NULL,
  direction VARCHAR(4) NOT NULL DEFAULT 'asc',
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_screen_sort (shop_id, user_id, grid_key),
  CONSTRAINT ck_screen_sort_dir CHECK (direction IN ('asc', 'desc'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS starting_numbers (
  shop_id BIGINT NOT NULL,
  kind VARCHAR(20) NOT NULL,
  start_value BIGINT NOT NULL DEFAULT 1,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (shop_id, kind),
  CONSTRAINT ck_starting_kind CHECK (kind IN
    ('workorders', 'ocsales', 'estimates', 'vehicles', 'employees',
     'customers'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;