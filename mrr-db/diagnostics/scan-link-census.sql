-- R1 diagnostic prototype. One bounded page, no business-data writes.
-- Required psql variables: after_id (exclusive), upper_id (inclusive), batch_size.
-- Optional summary=1 returns one JSON object with cursor, row count and classifications.
-- Use a least-privilege read-only role; keep output inside the hospital.
\set ON_ERROR_STOP on
\if :{?summary}
\else
\set summary 0
\endif

BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
SET LOCAL lock_timeout = '1s';

SELECT :'summary'::boolean AS census_summary \gset
\if :census_summary
WITH page AS MATERIALIZED (
    SELECT scan_id, link_state, candidate_state
    FROM app.scan_link_census_v1(:'after_id'::bigint, :'upper_id'::bigint, :'batch_size'::integer)
), counts AS (
    SELECT link_state, candidate_state, COUNT(*) AS row_count
    FROM page
    GROUP BY link_state, candidate_state
)
SELECT jsonb_build_object(
    'lastId', COALESCE(MAX(scan_id), :'after_id'::bigint),
    'scannedCount', COUNT(*),
    'states', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
            'linkState', link_state,
            'candidateState', candidate_state,
            'count', row_count
        ) ORDER BY link_state, candidate_state)
        FROM counts
    ), '[]'::jsonb)
)
FROM page;
\else
SELECT * FROM app.scan_link_census_v1(:'after_id'::bigint, :'upper_id'::bigint, :'batch_size'::integer)
ORDER BY scan_id;
\endif

COMMIT;
