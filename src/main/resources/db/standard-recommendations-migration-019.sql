-- 0019: standard recommendations library.
--
-- Legacy tblStandardRecommendations (kb/03-db-schema-raw.sql:1009:
-- RecID / RecTitle Text(50) / RecDetail Memo(255)) backs frmStrdRec
-- ("Standard Recommendations" datasheet, corpus 29451-29520:
-- txtRecTitle/txtRecDetail over
-- SELECT DISTINCTROW RecID, RecTitle, RecDetail FROM
-- tblStandardRecommendations). The library is 0 rows in the shop MDB
-- but the form is a maintained surface (WO detail recommendations),
-- so the ERRS counterpart is created empty. Shop-scoped like the
-- reminders family (migration 003).

CREATE TABLE standard_recommendations (
  recommendation_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  shop_id BIGINT NOT NULL,
  rec_title VARCHAR(50) NOT NULL,
  rec_detail VARCHAR(255) NOT NULL
);
