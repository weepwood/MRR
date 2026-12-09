-- R1 diagnostic prototype. One bounded page, no business-data writes.
-- Required psql variables: after_id (exclusive), upper_id (inclusive), batch_size.
-- Use a least-privilege read-only role; keep output inside the hospital.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
SET LOCAL lock_timeout = '1s';

WITH batch AS MATERIALIZED (
    SELECT id, archive_id, uploadflag,
           app.numeric_code_key(bah) AS bah_key,
           app.numeric_code_key(sjh) AS sjh_key,
           length(btrim(sjh)) AS sjh_length
    FROM app.mr_scan
    WHERE id > :'after_id'::bigint AND id <= :'upper_id'::bigint
    ORDER BY id
    LIMIT least(greatest(:'batch_size'::integer, 1), 10000)
), identity_input AS (
    SELECT *,
        CASE WHEN uploadflag IS NULL OR uploadflag = 0 THEN false
             WHEN bah_key IS NULL OR bah_key !~ '^[0-9]+$' THEN false
             WHEN sjh_key IS NOT NULL AND sjh_key !~ '^[0-9]+$' THEN false
             WHEN length(bah_key) >= 8 AND (sjh_key IS NULL OR sjh_length < 4) THEN false
             ELSE true END AS eligible
    FROM batch
), candidates AS (
    SELECT b.*, target.id AS existing_target,
           app.numeric_code_key(target.bah) AS target_bah,
           app.numeric_code_key(target.sjh) AS target_sjh,
           c.n, c.candidate_id, c.candidate_bah
    FROM identity_input b
    LEFT JOIN app.mr_archive target ON target.id = b.archive_id
    LEFT JOIN LATERAL (
        SELECT count(*) AS n, min(id) AS candidate_id, min(bah_key) AS candidate_bah
        FROM (
            (SELECT a.id, app.numeric_code_key(a.bah) AS bah_key
             FROM app.mr_archive a
             WHERE b.eligible AND b.sjh_key IS NOT NULL
               AND app.numeric_code_key(a.sjh) = b.sjh_key
             LIMIT 2)
            UNION ALL
            (SELECT a.id, app.numeric_code_key(a.bah) AS bah_key
             FROM app.mr_archive a
             WHERE b.eligible AND b.sjh_key IS NULL
               AND app.numeric_code_key(a.bah) = b.bah_key
             LIMIT 2)
        ) limited_candidates
    ) c ON true
), classified AS (
    SELECT *,
        CASE WHEN uploadflag IS NULL OR uploadflag = 0 THEN 'NOT_EVALUATED'
             WHEN NOT eligible THEN 'IDENTITY_INSUFFICIENT'
             WHEN n = 0 THEN 'NO_CANDIDATE'
             WHEN n > 1 THEN 'AMBIGUOUS'
             WHEN candidate_bah IS DISTINCT FROM bah_key THEN 'CODE_CONFLICT'
             ELSE 'UNIQUE_CANDIDATE' END AS candidate_state
    FROM candidates
)
SELECT id AS scan_id,
       CASE WHEN uploadflag IS NULL THEN 'ACTIVITY_UNKNOWN'
            WHEN uploadflag = 0 THEN 'INACTIVE'
            WHEN archive_id IS NULL THEN 'UNLINKED'
            WHEN existing_target IS NULL THEN 'ORPHAN'
            WHEN candidate_state = 'UNIQUE_CANDIDATE' AND candidate_id <> archive_id THEN 'LINKED_WRONG_TARGET'
            WHEN (bah_key IS NOT NULL AND target_bah IS NOT NULL AND bah_key <> target_bah)
              OR (sjh_key IS NOT NULL AND target_sjh IS NOT NULL AND sjh_key <> target_sjh)
              THEN 'LINKED_CODE_CONFLICT'
            WHEN candidate_state = 'UNIQUE_CANDIDATE' AND candidate_id = archive_id THEN 'LINKED_MATCH'
            ELSE 'LINKED_UNVERIFIED' END AS link_state,
       candidate_state
FROM classified
ORDER BY id;

COMMIT;
