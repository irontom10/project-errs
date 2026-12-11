-- part-group-migration-008.sql — legacy tblPartGroup (60 rows): parts
-- pricing groups with markup bands (Min1-5/Max1-5/Percent1-5), ABCD
-- prices (BPrice/CPrice/DPrice) and the auto-update flag (legacy column
-- "Upadate", sic). Maintained under Parts -> group forms (frmPartsGroups,
-- frmPartsGroupSub, frmPartsGroupsUpdateSub, BCD variants); tblParts.
-- GroupID links every legacy part (11438/11438) to a group — imported
-- into parts.group_id by tools/import_part_groups.py. Legacy tolerated
-- dangling refs (parts referencing GroupID 'GR' absent from the group
-- table) — parts.group_id stays free text, no FK.
CREATE TABLE IF NOT EXISTS part_groups (
  group_id VARCHAR(50) NOT NULL,
  shop_id BIGINT NOT NULL,
  description VARCHAR(50) NOT NULL DEFAULT '',
  update_flag TINYINT(1) NOT NULL DEFAULT 0,
  use_markup TINYINT(1) NOT NULL DEFAULT 0,
  min1 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max1 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent1 DECIMAL(9,4) NOT NULL DEFAULT 0,
  min2 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max2 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent2 DECIMAL(9,4) NOT NULL DEFAULT 0,
  min3 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max3 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent3 DECIMAL(9,4) NOT NULL DEFAULT 0,
  min4 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max4 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent4 DECIMAL(9,4) NOT NULL DEFAULT 0,
  min5 DECIMAL(19,4) NOT NULL DEFAULT 0,
  max5 DECIMAL(19,4) NOT NULL DEFAULT 0,
  percent5 DECIMAL(9,4) NOT NULL DEFAULT 0,
  b_price DECIMAL(9,4) NOT NULL DEFAULT 0,
  c_price DECIMAL(9,4) NOT NULL DEFAULT 0,
  d_price DECIMAL(9,4) NOT NULL DEFAULT 0,
  PRIMARY KEY (shop_id, group_id)
);
ALTER TABLE parts ADD COLUMN group_id VARCHAR(50) NULL;
