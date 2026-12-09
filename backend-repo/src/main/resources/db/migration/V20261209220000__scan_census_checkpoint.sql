-- Versioned read-only classification shared by diagnostics and managed batches.
CREATE FUNCTION app.scan_link_census_v1(p_after_id bigint,p_upper_id bigint,p_batch_size integer)
RETURNS TABLE(scan_id integer,link_state text,candidate_state text)
LANGUAGE sql STABLE AS $$
WITH batch AS MATERIALIZED (
    SELECT id, archive_id, uploadflag,
           app.numeric_code_key(bah) AS bah_key,
           app.numeric_code_key(sjh) AS sjh_key
    FROM app.mr_scan
    WHERE id > p_after_id AND id <= p_upper_id
    ORDER BY id
    LIMIT least(greatest(p_batch_size, 1), 10000)
), identity_input AS (
    SELECT *,
        CASE WHEN bah_key ~ '^[0-9]+$' AND length(bah_key) < 8 THEN bah_key
             WHEN bah_key ~ '^[0-9]+$' AND sjh_key ~ '^[0-9]+$' THEN sjh_key
        END AS shelf_key,
        (bah_key ~ '^[0-9]+$' AND length(bah_key) < 8
             AND sjh_key IS NOT NULL AND sjh_key <> bah_key) IS TRUE AS source_conflict
    FROM batch
), candidates AS (
    SELECT b.*, target.id AS existing_target,
           app.numeric_code_key(target.bah) AS target_bah,
           app.numeric_code_key(target.sjh) AS target_sjh,
           c.n, c.candidate_id, c.candidate_bah, c.master_conflict
    FROM identity_input b
    LEFT JOIN app.mr_archive target ON target.id = b.archive_id
    LEFT JOIN LATERAL (
        SELECT count(*) AS n, min(id) AS candidate_id, min(bah_key) AS candidate_bah,
               bool_or(bah_key ~ '^[0-9]+$' AND length(bah_key) < 8
                   AND sjh_key IS NOT NULL AND sjh_key <> bah_key) AS master_conflict
        FROM (
            (SELECT a.id, app.numeric_code_key(a.bah) AS bah_key,
                    app.numeric_code_key(a.sjh) AS sjh_key
             FROM app.mr_archive a
             WHERE b.uploadflag <> 0 AND NOT b.source_conflict AND b.shelf_key IS NOT NULL
               AND length(b.shelf_key) < 8
               AND app.numeric_code_key(a.bah) = b.shelf_key
             LIMIT 2)
            UNION
            (SELECT a.id, app.numeric_code_key(a.bah) AS bah_key,
                    app.numeric_code_key(a.sjh) AS sjh_key
             FROM app.mr_archive a
             WHERE b.uploadflag <> 0 AND NOT b.source_conflict AND b.shelf_key IS NOT NULL
               AND app.numeric_code_key(a.sjh) = b.shelf_key
             LIMIT 2)
        ) limited_candidates
    ) c ON true
), classified AS (
    SELECT *,
        CASE WHEN uploadflag IS NULL OR uploadflag = 0 THEN 'NOT_EVALUATED'
             WHEN source_conflict THEN 'CODE_CONFLICT'
             WHEN shelf_key IS NULL THEN 'IDENTITY_INSUFFICIENT'
             WHEN n = 0 THEN 'NO_CANDIDATE'
             WHEN n > 1 THEN 'AMBIGUOUS'
             WHEN master_conflict OR candidate_bah IS DISTINCT FROM bah_key THEN 'CODE_CONFLICT'
             ELSE 'UNIQUE_CANDIDATE' END AS candidate_state
    FROM candidates
)
SELECT id AS scan_id,
       CASE WHEN uploadflag IS NULL THEN 'ACTIVITY_UNKNOWN'
            WHEN uploadflag = 0 THEN 'INACTIVE'
            WHEN archive_id IS NULL THEN 'UNLINKED'
            WHEN existing_target IS NULL THEN 'ORPHAN'
            WHEN candidate_state = 'UNIQUE_CANDIDATE' AND candidate_id <> archive_id THEN 'LINKED_WRONG_TARGET'
            WHEN source_conflict
              OR (target_bah ~ '^[0-9]+$' AND length(target_bah) < 8
                  AND target_sjh IS NOT NULL AND target_sjh <> target_bah)
              OR (bah_key IS NOT NULL AND target_bah IS NOT NULL AND bah_key <> target_bah)
              OR (sjh_key IS NOT NULL AND target_sjh IS NOT NULL AND sjh_key <> target_sjh)
              THEN 'LINKED_CODE_CONFLICT'
            WHEN candidate_state = 'UNIQUE_CANDIDATE' AND candidate_id = archive_id THEN 'LINKED_MATCH'
            ELSE 'LINKED_UNVERIFIED' END AS link_state,
       candidate_state
FROM classified
ORDER BY id
$$;

CREATE TABLE app.mrr_scan_census_job (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    upper_id BIGINT NOT NULL CHECK (upper_id BETWEEN -2147483649 AND 2147483647),
    after_id BIGINT NOT NULL DEFAULT -2147483649 CHECK (after_id >= -2147483649),
    rule_version INTEGER NOT NULL CHECK (rule_version > 0),
    processed BIGINT NOT NULL DEFAULT 0 CHECK (processed >= 0),
    anomaly_count BIGINT NOT NULL DEFAULT 0 CHECK (anomaly_count >= 0),
    inactive_count BIGINT NOT NULL DEFAULT 0 CHECK (inactive_count >= 0),
    verified_count BIGINT NOT NULL DEFAULT 0 CHECK (verified_count >= 0),
    status VARCHAR(12) NOT NULL CHECK (status IN ('READY','PAUSED','COMPLETED','CANCELLED')),
    revision BIGINT NOT NULL DEFAULT 0 CHECK (revision >= 0),
    requested_by BIGINT NOT NULL CHECK (requested_by > 0),
    updated_by BIGINT NOT NULL CHECK (updated_by > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CHECK (after_id <= upper_id),
    CHECK (processed = anomaly_count + inactive_count + verified_count),
    CHECK ((status = 'COMPLETED') = (after_id = upper_id))
);
CREATE UNIQUE INDEX uq_scan_census_one_open ON app.mrr_scan_census_job ((true))
    WHERE status IN ('READY','PAUSED');

CREATE TABLE app.mrr_scan_census_issue (
    job_id BIGINT NOT NULL REFERENCES app.mrr_scan_census_job(id),
    scan_id INTEGER NOT NULL,
    link_state VARCHAR(32) NOT NULL CHECK (link_state IN ('ACTIVITY_UNKNOWN','UNLINKED','ORPHAN','LINKED_WRONG_TARGET','LINKED_CODE_CONFLICT','LINKED_UNVERIFIED')),
    candidate_state VARCHAR(32) NOT NULL CHECK (candidate_state IN ('NOT_EVALUATED','IDENTITY_INSUFFICIENT','NO_CANDIDATE','AMBIGUOUS','CODE_CONFLICT','UNIQUE_CANDIDATE')),
    observed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY(job_id,scan_id)
);
COMMENT ON TABLE app.mrr_scan_census_issue IS '逐行普查异常观测；不是确认缺失或修复授权，不保存姓名/原始编号/文件路径';
