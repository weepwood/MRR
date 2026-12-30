-- Local staff only. Never send results outside the authorized environment.
-- Replace the five AFTER cursors with last source_id of each type. Each page includes matches.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, app;
SET LOCAL row_security = off;
SET LOCAL statement_timeout = '45s';
SET LOCAL lock_timeout = '1s';
WITH cursors AS (
    SELECT '-9223372036854775808'::bigint AS after_master,
           '-9223372036854775808'::bigint AS after_patient,
           '-9223372036854775808'::bigint AS after_statistics,
           '-9223372036854775808'::bigint AS after_box,
           '-9223372036854775808'::bigint AS after_scan,
           100 AS page_size
), scans AS MATERIALIZED (
    SELECT s.id,s.bah,s.sjh,s.archive_id,s.uploadflag
    FROM app.mr_scan s WHERE s.id>(SELECT after_scan FROM cursors)
    ORDER BY s.id LIMIT (SELECT page_size FROM cursors)
), page(kind,source_id,current_archive_id,candidate_archive_id,reason,link_state,review,rule_version) AS (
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
)
SELECT kind,source_id::text AS source_id,current_archive_id::text AS current_archive_id,
       candidate_archive_id::text AS candidate_archive_id,reason,link_state,review,rule_version
FROM page ORDER BY kind,page.source_id;
COMMIT;
