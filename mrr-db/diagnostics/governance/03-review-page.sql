-- Local staff only. Never send results outside the authorized environment.
-- Replace the five AFTER cursors with last source_id of each type. Each page includes matches.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, app;
SET LOCAL row_security = off;
SET LOCAL statement_timeout = '45s';
SET LOCAL lock_timeout = '1s';
-- To locate one 05 example, set BOTH focus_source (Chinese source label) and focus_id.
-- A missing example returns no rows. Never substitute the next source record.
WITH params AS (
    SELECT NULL::text AS focus_source, NULL::bigint AS focus_id
), cursors AS (
    SELECT coalesce(focus_id-1,'-9223372036854775808'::bigint) AS after_master,
           coalesce(focus_id-1,'-9223372036854775808'::bigint) AS after_patient,
           coalesce(focus_id-1,'-9223372036854775808'::bigint) AS after_statistics,
           coalesce(focus_id-1,'-9223372036854775808'::bigint) AS after_box,
           coalesce(focus_id-1,'-9223372036854775808'::bigint) AS after_scan,
           CASE WHEN focus_id IS NULL THEN 100 ELSE 1 END AS page_size
    FROM params WHERE focus_id IS NULL OR focus_id>'-9223372036854775808'::bigint
), scans AS MATERIALIZED (
    SELECT s.id,s.bah,s.sjh,s.archive_id,s.uploadflag
    FROM app.mr_scan s WHERE s.id>(SELECT after_scan FROM cursors)
    ORDER BY s.id LIMIT (SELECT page_size FROM cursors)
), page(kind,source_id,current_archive_id,candidate_archive_id,reason,link_state,review,rule_version) AS MATERIALIZED (
    SELECT 'MASTER',r.master_id,r.master_id,NULL::bigint,r.resolution_state,
        'MASTER',r.identity_state,r.rule_version
    FROM cursors c CROSS JOIN LATERAL app.archive_identity_census_v1(c.after_master,
        greatest(c.after_master,(SELECT max(id) FROM app.mr_archive)),c.page_size) r
    UNION ALL
    SELECT 'PATIENT',r.source_id,r.current_archive_id,r.candidate_archive_id,r.resolution_state,
           r.link_state,r.proposal_state,r.rule_version
    FROM cursors c CROSS JOIN LATERAL app.archive_patient_reconciliation_v1(c.after_patient,
        greatest(c.after_patient,(SELECT max(id) FROM app.mr_patient)),c.page_size) r
    UNION ALL
    SELECT 'STATISTICS',r.source_id,r.current_archive_id,r.candidate_archive_id,r.resolution_state,
           r.link_state,r.proposal_state,r.rule_version
    FROM cursors c CROSS JOIN LATERAL app.archive_source_reconciliation_v1('STATISTICS',c.after_statistics,
        greatest(c.after_statistics,(SELECT max(id) FROM app.mr_statistics)),c.page_size) r
    UNION ALL
    SELECT 'BOX',r.source_id,r.current_archive_id,r.candidate_archive_id,r.resolution_state,
           r.link_state,r.proposal_state,r.rule_version
    FROM cursors c CROSS JOIN LATERAL app.archive_source_reconciliation_v1('BOX',c.after_box,
        greatest(c.after_box,(SELECT max(id) FROM app.mr_archive_box_record)),c.page_size) r
    UNION ALL
    SELECT 'SCAN',s.id,s.archive_id,r.archive_id,r.resolution_state,
           CASE WHEN s.archive_id IS NULL THEN 'UNLINKED'
                WHEN a.id IS NULL THEN 'ORPHAN'
                WHEN r.archive_id=s.archive_id THEN 'LINKED_MATCH'
                WHEN r.archive_id IS NOT NULL THEN 'LINKED_WRONG_TARGET'
                ELSE 'LINKED_UNVERIFIED' END,
           CASE WHEN s.uploadflag=0 THEN 'INACTIVE' WHEN s.uploadflag IS NULL THEN 'UNKNOWN' ELSE 'ACTIVE' END,
           r.rule_version
    FROM scans s LEFT JOIN app.mr_archive a ON a.id=s.archive_id
    CROSS JOIN LATERAL app.resolve_archive_identity_v1(s.bah,s.sjh) r
), raw(kind,source_id,activity,target,bah,sjh) AS (
    -- Look up only this bounded page. Original identifiers never leave the query.
    SELECT '主档',a.id,'全部',a.id,a.bah,a.sjh FROM page p
    JOIN app.mr_archive a ON a.id=p.source_id WHERE p.kind='MASTER'
    UNION ALL
    SELECT '住院',a.id,'全部',a.archive_id,a.bah,a.sjh FROM page p
    JOIN app.mr_patient a ON a.id=p.source_id WHERE p.kind='PATIENT'
    UNION ALL
    SELECT '统计',a.id,'全部',a.archive_id,a.bah,a.sjh FROM page p
    JOIN app.mr_statistics a ON a.id=p.source_id WHERE p.kind='STATISTICS'
    UNION ALL
    SELECT '装箱',a.id,CASE WHEN a.status='NORMAL' THEN '正常' ELSE '其他状态' END,a.archive_id,a.bah,a.sjh
    FROM page p JOIN app.mr_archive_box_record a ON a.id=p.source_id WHERE p.kind='BOX'
    UNION ALL
    SELECT '扫描',a.id,CASE WHEN a.uploadflag IS NULL THEN '状态未知' WHEN a.uploadflag=0 THEN '失效' ELSE '有效' END,
           a.archive_id,a.bah,a.sjh
    FROM page p JOIN app.mr_scan a ON a.id=p.source_id WHERE p.kind='SCAN'
), sources AS MATERIALIZED (
    SELECT kind,source_id,activity,target,coalesce(app.numeric_code_key(bah),'') AS bah,
           coalesce(app.numeric_code_key(sjh),'') AS sjh
    FROM raw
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
    SELECT s.kind,s.source_id,s.activity,r.rule_version,r.resolution_state AS reason,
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
), assessed AS (
    SELECT p.*,o.kind AS summary_source,o.activity AS summary_scope,o.link AS summary_link_state,
           o.reason AS summary_finding,o.rule_version AS summary_rule_version,
           CASE WHEN o.link='STOP' OR p.rule_version IS DISTINCT FROM CASE WHEN p.kind='PATIENT' THEN 2 ELSE 1 END
                     THEN 'STOP'
                WHEN o.link IN ('ORPHAN','LINKED_WRONG_TARGET','LINKED_CODE_CONFLICT')
                  OR p.link_state IN ('ORPHAN','LINKED_WRONG_TARGET','LINKED_CODE_CONFLICT')
                  OR p.review='PATIENT_EVIDENCE_CONFLICT' THEN 'HOLD'
                WHEN o.link='MASTER_REVIEW' THEN 'MASTER_REVIEW'
                WHEN o.link IN ('UNLINKED','LINKED_UNVERIFIED') OR p.link_state IN ('UNLINKED','LINKED_UNVERIFIED')
                  OR p.review IN ('REVIEW_REQUIRED','PATIENT_MULTIPLE_SOURCES','PATIENT_LIMIT_REACHED') THEN 'REVIEW'
                ELSE 'VERIFY' END AS priority
    FROM page p JOIN observed o ON o.source_id=p.source_id AND o.kind=CASE p.kind
        WHEN 'MASTER' THEN '主档' WHEN 'PATIENT' THEN '住院' WHEN 'STATISTICS' THEN '统计'
        WHEN 'BOX' THEN '装箱' WHEN 'SCAN' THEN '扫描' END
)
SELECT kind,source_id::text AS source_id,current_archive_id::text AS current_archive_id,
       candidate_archive_id::text AS candidate_archive_id,reason,link_state,review,rule_version,
       summary_source,summary_scope,summary_link_state,summary_finding,summary_rule_version,priority,
       CASE priority WHEN 'STOP' THEN '停止，核对规则版本和解析结果'
            WHEN 'HOLD' THEN '优先核查，暂停争议记录调阅和导出'
            WHEN 'MASTER_REVIEW' THEN '先核主档和上架号，禁止自动归并'
            WHEN 'REVIEW' THEN '核实原始登记和住院证据，禁止自动关联'
            ELSE '保留原值，核实住院归属' END AS next_step
FROM assessed CROSS JOIN params
WHERE (focus_source IS NULL AND focus_id IS NULL)
   OR (summary_source=focus_source AND assessed.source_id=focus_id)
ORDER BY kind,assessed.source_id;
COMMIT;
