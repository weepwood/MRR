-- Attribution is a source-code observation, not a confirmed archive relationship.
-- NULL is historical/unclassified; 0 is explicitly unresolved; positive is observed shelf key.
ALTER TABLE app.mrr_scan_census_issue ADD COLUMN observed_shelf bigint CHECK(observed_shelf >= 0);
ALTER TABLE app.mrr_scan_census_job
    ADD COLUMN attributed_count bigint NOT NULL DEFAULT 0 CHECK(attributed_count >= 0),
    ADD COLUMN unresolved_count bigint NOT NULL DEFAULT 0 CHECK(unresolved_count >= 0),
    ADD CHECK(attributed_count + unresolved_count <= anomaly_count);

CREATE INDEX idx_scan_census_issue_shelf_cursor
    ON app.mrr_scan_census_issue(job_id,observed_shelf,scan_id) WHERE observed_shelf IS NOT NULL;

CREATE TABLE app.mrr_scan_census_shelf (
    job_id bigint NOT NULL REFERENCES app.mrr_scan_census_job(id),
    observed_shelf bigint NOT NULL CHECK(observed_shelf >= 0),
    observed_count bigint NOT NULL CHECK(observed_count > 0),
    unlinked_count bigint NOT NULL CHECK(unlinked_count >= 0 AND unlinked_count <= observed_count),
    no_candidate_count bigint NOT NULL CHECK(no_candidate_count >= 0 AND no_candidate_count <= observed_count),
    PRIMARY KEY(job_id,observed_shelf)
);
COMMENT ON TABLE app.mrr_scan_census_shelf IS '按影像原始编号规则归集的异常观测，0表示无法安全归集，不代表主档存在或已确认关联';

CREATE FUNCTION app.scan_census_observed_shelf_v1(bah text,sjh text,link_state text,candidate_state text)
RETURNS bigint LANGUAGE sql IMMUTABLE AS $$
    WITH keys AS (
        SELECT app.numeric_code_key(bah) AS b, app.numeric_code_key(sjh) AS s
    ), proposed AS (
        SELECT CASE
            WHEN link_state = 'ACTIVITY_UNKNOWN' OR link_state = 'LINKED_CODE_CONFLICT'
                OR candidate_state NOT IN ('NO_CANDIDATE','UNIQUE_CANDIDATE') THEN NULL
            WHEN b ~ '^[0-9]+$' AND length(b)<8 AND (s IS NULL OR s=b) THEN b
            WHEN b ~ '^[0-9]+$' AND length(b)>=8 AND s ~ '^[0-9]+$' THEN s
        END AS k FROM keys
    )
    SELECT CASE WHEN k ~ '^[0-9]{1,19}$' THEN
        CASE WHEN k::numeric BETWEEN 1 AND 9223372036854775807 THEN k::bigint ELSE 0 END
        ELSE 0 END
    FROM proposed
$$;
