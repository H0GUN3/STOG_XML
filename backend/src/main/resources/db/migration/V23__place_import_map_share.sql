-- LINK-IMPORT-004: places shared from Kakao Map and Naver Map reuse the link import job and candidate rows.
ALTER TABLE place_import_job DROP CONSTRAINT place_import_job_provider;
ALTER TABLE place_import_job ADD CONSTRAINT place_import_job_provider CHECK (provider IN ('INSTAGRAM','KAKAO_MAP','NAVER_MAP'));
