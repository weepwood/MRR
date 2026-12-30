-- Complete counts for a fixed, restored copy. Do not run on a busy primary.
-- No source IDs, raw medical codes, names, identity documents or paths in the result.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, app;
SET LOCAL row_security = off;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '15min';
SET LOCAL max_parallel_workers_per_gather = 0;
WITH sources(kind, activity, target, bah, sjh, n) AS MATERIALIZED (
    SELECT '主档', '全部', id, coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), 1::bigint
    FROM app.mr_archive
    UNION ALL
    SELECT '住院', '全部', archive_id, coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), 1
    FROM app.mr_patient
    UNION ALL
    SELECT '统计', '全部', archive_id, coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), 1
    FROM app.mr_statistics
    UNION ALL
    SELECT '装箱', CASE WHEN status='NORMAL' THEN '正常' ELSE '其他状态' END, archive_id,
           coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), 1
    FROM app.mr_archive_box_record
    UNION ALL
    SELECT '扫描', activity, archive_id, coalesce(app.numeric_code_key(bah),''), coalesce(app.numeric_code_key(sjh),''), n
    FROM (
        SELECT CASE WHEN uploadflag IS NULL THEN '状态未知' WHEN uploadflag=0 THEN '失效' ELSE '有效' END AS activity,
               archive_id, bah, sjh, count(*) AS n
        FROM app.mr_scan GROUP BY 1,2,3,4
    ) grouped_scan
), baseline AS MATERIALIZED (
    -- Count before any candidate or master join. n is the original scan row weight.
    SELECT kind,activity,sum(n)::bigint AS qty FROM sources GROUP BY kind,activity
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
    SELECT s.kind, s.activity, s.n, r.resolution_state AS reason,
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
), totals AS MATERIALIZED (
    SELECT kind,activity,link,reason,sum(n)::bigint AS qty FROM observed GROUP BY 1,2,3,4
), ledger AS (
    SELECT kind,activity,link,reason,qty,
        CASE WHEN link='STOP' THEN '停止，核查版本'
             WHEN link IN ('ORPHAN','LINKED_WRONG_TARGET','LINKED_CODE_CONFLICT') THEN '优先核查，暂停争议记录调阅'
             WHEN link='MASTER_REVIEW' THEN '先核主档和上架号'
             WHEN link='LINKED_UNVERIFIED' THEN '已有引用，需补证'
             WHEN link IN ('MASTER_UNIQUE','LINKED_MATCH') THEN '编号吻合，保留原值'
             WHEN reason='UNIQUE_MATCH' THEN '编号候选，需核实住院及权威材料'
             WHEN reason='NO_MATCH' THEN '追查缺失主档来源'
             WHEN reason='AMBIGUOUS' THEN '多主档，禁止自动选择'
             ELSE '核对原始编号和住院来源' END AS action
    FROM totals
    UNION ALL
    SELECT v.kind,'全部','TOTAL','ALL',coalesce(sum(t.qty),0)::bigint,'总行数，勿与分项相加'
    FROM (VALUES ('主档'),('住院'),('统计'),('装箱'),('扫描')) v(kind)
    LEFT JOIN baseline t USING(kind) GROUP BY v.kind
), claims AS (
    SELECT p.id,p.idcard COLLATE "C" AS document,k.shelf_key
    FROM app.mr_patient p CROSS JOIN LATERAL app.archive_identity_key_v1(NULL,p.sjh) k
    WHERE k.shelf_key IS NOT NULL AND nullif(btrim(p.idcard),'') IS NOT NULL
    UNION ALL
    SELECT p.id,p.idcard COLLATE "C",app.numeric_code_key(p.bah)
    FROM app.mr_patient p WHERE app.numeric_code_key(p.bah) ~ '^[1-9][0-9]{0,6}$'
      AND app.numeric_code_key(p.bah) IS DISTINCT FROM app.numeric_code_key(p.sjh)
      AND nullif(btrim(p.idcard),'') IS NOT NULL
), conflicts AS (
    SELECT shelf_key FROM claims GROUP BY shelf_key HAVING min(document)<>max(document)
), extra AS (
    SELECT '证件' AS kind,'上架号组' AS activity,'CROSS_CHECK' AS link,'PATIENT_SHELF_ID_CONFLICT' AS reason,
           count(*) AS qty,'同上架号不同非空证件，逐组核对' AS action FROM conflicts
    UNION ALL
    SELECT '证件','住院行','CROSS_CHECK','DOCUMENT_MISSING',count(*),'缺证件不自动串联历史'
    FROM app.mr_patient WHERE nullif(btrim(idcard),'') IS NULL
    UNION ALL
    SELECT '证件','住院行','CROSS_CHECK','DOCUMENT_FORMAT',count(*),'证件格式或占位值待核，不作有效性认定'
    FROM app.mr_patient WHERE nullif(btrim(idcard),'') IS NOT NULL
        AND (idcard !~ '^[0-9]{15}([0-9]{2}[0-9Xx])?$' OR idcard ~ '^([0-9])\1{14}')
    UNION ALL
    SELECT '住院','主档组','CROSS_CHECK','MULTIPLE_PATIENT_LINKS',count(*),'一份主档关联多条住院登记，核查唯一约束'
    FROM (SELECT archive_id FROM app.mr_patient WHERE archive_id IS NOT NULL GROUP BY archive_id HAVING count(*)>1) d
    UNION ALL
    SELECT '统计','统计行','CROSS_CHECK','NO_ACTIVE_SCAN',count(*),'已挂主档无有效扫描，核对扫描进度与归属'
    FROM app.mr_statistics t JOIN app.mr_archive a ON a.id=t.archive_id
    WHERE NOT EXISTS (SELECT FROM app.mr_scan s WHERE s.archive_id=a.id AND s.uploadflag<>0)
), integrity AS MATERIALIZED (
    -- Missing, extra and shifted buckets must all fail, including an unexpected zero bucket.
    SELECT NOT EXISTS (
        SELECT FROM baseline b FULL JOIN (
            SELECT kind,activity,sum(qty) AS qty,bool_or(link='STOP') AS invalid
            FROM totals GROUP BY kind,activity
        ) t USING (kind,activity)
        WHERE b.qty IS DISTINCT FROM t.qty OR t.invalid
    ) AS ok
)
SELECT kind AS source, activity AS scope, link AS link_state, reason AS finding, qty AS row_count, action AS next_step
FROM (SELECT * FROM ledger UNION ALL SELECT * FROM extra) report
WHERE (SELECT ok FROM integrity)
UNION ALL
SELECT '核对','全部','STOP','INTEGRITY_FAILED',NULL::bigint,'核对失败，停止使用本批结果'
WHERE NOT (SELECT ok FROM integrity)
ORDER BY source, scope, link_state, finding;
COMMIT;
