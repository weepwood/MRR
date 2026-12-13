-- Aggregate incrementally with the original scan batch, never count millions on dashboard load.
CREATE TABLE app.mrr_scan_census_category (
    job_id BIGINT NOT NULL REFERENCES app.mrr_scan_census_job(id),
    link_state VARCHAR(32) NOT NULL,
    candidate_state VARCHAR(32) NOT NULL,
    observed_count BIGINT NOT NULL CHECK(observed_count>0),
    PRIMARY KEY(job_id,link_state,candidate_state)
);
-- Census tables are new and undeployed; verify their size before any production migration.
CREATE INDEX idx_scan_census_issue_link_cursor ON app.mrr_scan_census_issue(job_id,link_state,scan_id);
CREATE INDEX idx_scan_census_issue_candidate_cursor ON app.mrr_scan_census_issue(job_id,candidate_state,scan_id);
COMMENT ON TABLE app.mrr_scan_census_category IS '逐批累计的异常二维分类；历史未覆盖部分不得当作零';
