-- Old internal jobs need no fabricated request key.
ALTER TABLE app.mrr_scan_census_job ADD COLUMN creation_key uuid;
ALTER TABLE app.mrr_shelf_census_job ADD COLUMN creation_key uuid;
CREATE UNIQUE INDEX uq_scan_census_creation_key ON app.mrr_scan_census_job(requested_by,creation_key) WHERE creation_key IS NOT NULL;
CREATE UNIQUE INDEX uq_shelf_census_creation_key ON app.mrr_shelf_census_job(requested_by,creation_key) WHERE creation_key IS NOT NULL;
