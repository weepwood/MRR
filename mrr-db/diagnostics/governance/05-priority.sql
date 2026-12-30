-- Hospital only. Work from the same frozen copy as 02. Contains internal IDs.
-- Use the last group_no for after_group. Each page recomputes the full priority list.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, app;
SET LOCAL row_security = off;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '15min';
SET LOCAL max_parallel_workers_per_gather = 0;
WITH params AS (SELECT 0::bigint AS after_group, 100 AS page_size),
sources(kind, activity, target, bah, sjh, n, first_id) AS MATERIALIZED (
    SELECT '主档', '全部', id, coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), 1::bigint,id
    FROM app.mr_archive
    UNION ALL
    SELECT '住院', '全部', archive_id, coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), 1,id
    FROM app.mr_patient WHERE archive_id IS NOT NULL
    UNION ALL
    SELECT '统计', '全部', archive_id, coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), 1,id
    FROM app.mr_statistics WHERE archive_id IS NOT NULL
    UNION ALL
    SELECT '装箱', CASE WHEN status='NORMAL' THEN '正常' ELSE '其他状态' END, archive_id,
           coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), 1,id
    FROM app.mr_archive_box_record WHERE archive_id IS NOT NULL
    UNION ALL
    SELECT '扫描', activity, archive_id, coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), n, first_id
    FROM (
        SELECT CASE WHEN uploadflag IS NULL THEN '状态未知' WHEN uploadflag=0 THEN '失效' ELSE '有效' END AS activity,
               archive_id, bah, sjh, count(*) AS n, min(id) AS first_id
        FROM app.mr_scan WHERE archive_id IS NOT NULL GROUP BY 1,2,3,4
    ) grouped_scan
), resolved AS MATERIALIZED (
    -- Resolve each normalized pair once, never build a second set of ownership rules.
    SELECT pairs.bah, pairs.sjh, r.archive_id, r.effective_sjh, r.resolution_state, r.rule_version, r.matches
    FROM (SELECT DISTINCT bah,sjh FROM sources) pairs
    -- A missing and a duplicated resolution can cancel each other in an overall count.
    LEFT JOIN LATERAL (
        SELECT x.archive_id,x.effective_sjh,x.resolution_state,x.rule_version,count(*) OVER () AS matches
        FROM app.resolve_archive_identity_v1(pairs.bah,pairs.sjh) x
    ) r ON true
), observed AS (
    SELECT s.kind, s.activity, s.n, s.first_id, s.target, r.archive_id AS candidate, r.resolution_state AS reason,
       CASE WHEN r.matches IS DISTINCT FROM 1 OR r.rule_version IS DISTINCT FROM 1
                 OR r.resolution_state IS NULL OR r.resolution_state NOT IN
                    ('UNIQUE_MATCH','SHELF_ONLY_CANDIDATE','AMBIGUOUS','CODE_CONFLICT',
                     'NO_MATCH','INVALID_CODE','IDENTITY_INSUFFICIENT') THEN 'STOP'
            WHEN s.kind='主档' THEN
                CASE WHEN r.archive_id=s.target AND r.resolution_state='UNIQUE_MATCH' THEN 'MASTER_UNIQUE'
                     ELSE 'MASTER_REVIEW' END
            WHEN s.target IS NULL THEN 'UNLINKED'
            WHEN a.id IS NULL THEN 'ORPHAN'
            WHEN r.resolution_state='UNIQUE_MATCH' AND r.archive_id=s.target THEN 'LINKED_MATCH'
            WHEN r.resolution_state='UNIQUE_MATCH' THEN 'LINKED_WRONG_TARGET'
            WHEN r.resolution_state='CODE_CONFLICT' OR k.identity_state='CODE_CONFLICT'
                 OR app.numeric_code_key(a.bah) <> nullif(s.bah,'')
                 OR app.numeric_code_key(a.sjh) <> nullif(s.sjh,'')
                 OR r.effective_sjh <> k.shelf_key THEN 'LINKED_CODE_CONFLICT'
            ELSE 'LINKED_UNVERIFIED' END AS link
    FROM sources s LEFT JOIN resolved r ON r.bah=s.bah AND r.sjh=s.sjh
    LEFT JOIN app.mr_archive a ON a.id=s.target
    CROSS JOIN LATERAL app.archive_identity_key_v1(a.bah,a.sjh) k
), findings AS (
    SELECT kind,activity,link,reason,target,candidate,
           sum(n)::bigint AS affected, min(first_id) AS example_id
    FROM observed
    WHERE link IN ('STOP','ORPHAN','LINKED_WRONG_TARGET','LINKED_CODE_CONFLICT','MASTER_REVIEW')
    GROUP BY kind,activity,link,reason,target,candidate
), queue AS (
    SELECT row_number() OVER (ORDER BY
          CASE WHEN link='STOP' THEN 0
               WHEN activity IN ('失效','其他状态') THEN 3
               WHEN link='MASTER_REVIEW' THEN 2 ELSE 1 END,
          affected DESC, kind COLLATE "C", example_id) AS group_no,
          count(*) OVER () AS total_groups, *
    FROM findings
)
SELECT group_no,total_groups,kind AS source,activity AS scope,link AS link_state,reason AS finding,
       affected AS affected_rows,example_id::text AS example_source_id,
       target::text AS current_archive_id,candidate::text AS candidate_archive_id
FROM queue WHERE group_no > (SELECT after_group FROM params)
ORDER BY group_no LIMIT (SELECT page_size FROM params);
COMMIT;
