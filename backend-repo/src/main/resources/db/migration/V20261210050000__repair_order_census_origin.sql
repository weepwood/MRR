-- Preserve legacy sample origins. Do not create synthetic successful quality runs.
ALTER TABLE app.mrr_census_review_event ADD CONSTRAINT uq_census_review_event_scan_origin UNIQUE(id,job_id,scan_id);
ALTER TABLE app.mrr_data_quality_repair_order
    ALTER COLUMN issue_id DROP NOT NULL,
    ADD COLUMN census_job_id bigint,
    ADD COLUMN census_review_event_id bigint,
    ADD CONSTRAINT fk_repair_census_review FOREIGN KEY(census_review_event_id,census_job_id,scan_id)
        REFERENCES app.mrr_census_review_event(id,job_id,scan_id),
    ADD CONSTRAINT fk_repair_census_observation FOREIGN KEY(census_job_id,scan_id)
        REFERENCES app.mrr_scan_census_issue(job_id,scan_id),
    ADD CONSTRAINT ck_repair_evidence_origin CHECK (
        (issue_id IS NOT NULL AND census_job_id IS NULL AND census_review_event_id IS NULL)
        OR (issue_id IS NULL AND census_job_id IS NOT NULL AND census_review_event_id IS NOT NULL
            AND entity_type='mr_scan' AND scan_id IS NOT NULL)
    );
CREATE INDEX idx_repair_census_origin ON app.mrr_data_quality_repair_order(census_job_id,scan_id,id DESC)
    WHERE census_job_id IS NOT NULL;
