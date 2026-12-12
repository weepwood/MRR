-- Snapshot only. No class grants write approval or guarantees future recovery.
-- Use scan IDs (exclusive after_id, inclusive upper_id) and batch_size 1..1000.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
SET LOCAL lock_timeout = '1s';
SELECT 1 / (:'after_id'::bigint <= :'upper_id'::bigint AND :'batch_size'::integer BETWEEN 1 AND 1000)::int AS valid_scope \gset
WITH page AS MATERIALIZED (
    SELECT scan_id, link_state, candidate_state
    FROM app.scan_link_census_v1(:'after_id'::bigint, :'upper_id'::bigint, :'batch_size'::integer)
), candidates AS MATERIALIZED (
    SELECT s.bah, s.sjh
    FROM page p JOIN app.mr_scan s ON s.id=p.scan_id
    WHERE p.link_state='UNLINKED' AND p.candidate_state='UNIQUE_CANDIDATE'
), risk AS MATERIALIZED (
    SELECT CASE
        WHEN r.archive_id IS NULL OR (length(app.numeric_code_key(s.bah)) >= 8
             AND length(coalesce(btrim(s.sjh),'')) < 4) THEN 'identityReview'
        WHEN nullif(btrim(s.sjh),'') IS NOT NULL THEN 'explicitShelf'
        -- Same no-create resolver used by DataQualityRepairOrderService.compensate.
        WHEN app.resolve_archive_id(s.bah,s.sjh,false) IS NOT NULL THEN 'autoRelink'
        ELSE 'manualReview'
    END AS reason
    FROM candidates s CROSS JOIN LATERAL app.resolve_archive_identity_v1(s.bah,s.sjh) r
)
SELECT jsonb_build_object(
    'lastId',coalesce((SELECT max(scan_id) FROM page),:'after_id'::bigint),
    'scannedCount',(SELECT count(*) FROM page),
    'uniqueUnlinked',count(*),
    'identityReview',count(*) FILTER (WHERE reason='identityReview'),
    'explicitShelf',count(*) FILTER (WHERE reason='explicitShelf'),
    'autoRelink',count(*) FILTER (WHERE reason='autoRelink'),
    'manualReview',count(*) FILTER (WHERE reason='manualReview')
) FROM risk;
COMMIT;
