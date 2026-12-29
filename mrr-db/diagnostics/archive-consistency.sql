-- One bounded page per source, on a frozen, approved copy. Use archive_consistency.py.
\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, app;
-- Fail if row policies would silently omit records from a denominator.
SET LOCAL row_security = off;
SET LOCAL statement_timeout = '10s';
SET LOCAL lock_timeout = '1s';
SELECT true AS valid_batch WHERE :'batch_size'::int BETWEEN 1 AND 1000 \gset

WITH page AS MATERIALIZED (
    (SELECT 'scan' AS kind, id::bigint AS id, archive_id, bah::text, sjh::text,
            CASE WHEN uploadflag IS NULL THEN 'unknown'
                 WHEN uploadflag = 0 THEN 'inactive' ELSE 'active' END AS activity
     FROM app.mr_scan
     WHERE :'after_scan' = '' OR id > nullif(:'after_scan','')::bigint
     ORDER BY id LIMIT :'batch_size'::int)
    UNION ALL
    (SELECT 'statistics', id::bigint, archive_id, bah, sjh, 'all'
     FROM app.mr_statistics
     WHERE :'after_statistics' = '' OR id > nullif(:'after_statistics','')::bigint
     ORDER BY id LIMIT :'batch_size'::int)
    UNION ALL
    (SELECT 'box', id::bigint, archive_id, bah, sjh, 'all'
     FROM app.mr_archive_box_record
     WHERE :'after_box' = '' OR id > nullif(:'after_box','')::bigint
     ORDER BY id LIMIT :'batch_size'::int)
), checked AS (
    SELECT p.kind, p.activity, r.resolution_state, r.rule_version,
           CASE WHEN p.archive_id IS NULL THEN 'UNLINKED'
                WHEN a.id IS NULL THEN 'ORPHAN'
                WHEN r.resolution_state = 'UNIQUE_MATCH' AND r.archive_id = a.id THEN 'LINKED_MATCH'
                WHEN r.resolution_state = 'UNIQUE_MATCH' THEN 'LINKED_WRONG_TARGET'
                -- Subdivide M2 LINKED_UNVERIFIED, keeping the M1 reason as a separate dimension.
                WHEN r.resolution_state = 'CODE_CONFLICT'
                  OR k.identity_state = 'CODE_CONFLICT'
                  OR app.numeric_code_key(p.bah) <> app.numeric_code_key(a.bah)
                  OR app.numeric_code_key(p.sjh) <> app.numeric_code_key(a.sjh)
                  OR r.effective_sjh <> k.shelf_key THEN 'LINKED_CODE_CONFLICT'
                ELSE 'LINKED_UNVERIFIED' END AS link
    FROM page p
    LEFT JOIN app.mr_archive a ON a.id = p.archive_id
    CROSS JOIN LATERAL app.archive_identity_key_v1(a.bah, a.sjh) k
    CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah, p.sjh) r
), groups AS (
    SELECT kind, activity, link, resolution_state AS reason, rule_version, count(*) AS n
    FROM checked GROUP BY kind, activity, link, resolution_state, rule_version
), bounds AS (
    SELECT 'scan' AS kind, 'app.mr_scan'::regclass::oid AS oid, min(id)::text AS lo, max(id)::text AS hi FROM app.mr_scan
    UNION ALL
    SELECT 'statistics', 'app.mr_statistics'::regclass::oid, min(id)::text, max(id)::text FROM app.mr_statistics
    UNION ALL
    SELECT 'box', 'app.mr_archive_box_record'::regclass::oid, min(id)::text, max(id)::text FROM app.mr_archive_box_record
    UNION ALL
    SELECT 'master', 'app.mr_archive'::regclass::oid, min(id)::text, max(id)::text FROM app.mr_archive
), progress AS (
    SELECT kind, max(id)::text AS last_id, count(*) AS n FROM page GROUP BY kind
)
SELECT jsonb_build_object(
    'database', (SELECT jsonb_build_object('oid', oid, 'started', extract(epoch FROM pg_postmaster_start_time())::text)
                 FROM pg_database WHERE datname = current_database()),
    'bounds', (SELECT jsonb_object_agg(kind, to_jsonb(b) - 'kind') FROM bounds b),
    'progress', coalesce((SELECT jsonb_object_agg(kind, to_jsonb(p) - 'kind') FROM progress p), '{}'),
    'groups', coalesce((SELECT jsonb_agg(g) FROM groups g), '[]')
);
COMMIT;
