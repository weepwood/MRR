-- Read-only checkpoint for a completed scan census. Page ALL issues before filtering.
-- job_id, after_id (exclusive scan ID, initially -2147483649), batch_size (1..1000).
\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '10s';
SET LOCAL lock_timeout = '1s';
SELECT upper_id,revision,anomaly_count,extract(epoch FROM created_at) AS created FROM app.mrr_scan_census_job
WHERE id=:'job_id'::bigint AND status='COMPLETED' AND rule_version=1
  AND :'after_id'::bigint BETWEEN -2147483649 AND upper_id
  AND :'batch_size'::integer BETWEEN 1 AND 1000
\gset census_
WITH page AS MATERIALIZED (
    SELECT job_id,scan_id,link_state
    FROM app.mrr_scan_census_issue
    WHERE job_id=:'job_id'::bigint AND scan_id>:'after_id'::bigint AND scan_id<=:'census_upper_id'::bigint
    ORDER BY scan_id LIMIT :'batch_size'::integer
), checks AS MATERIALIZED (
    SELECT p.scan_id,coalesce(o.status,'NO_ORDER') AS state,
           s.id IS NULL AS missing,
           o.id IS NULL AND s.archive_id IS NOT NULL AS linked_without_order,
           s.id IS NOT NULL AND CASE
               WHEN o.status IN ('APPLIED','VERIFIED') THEN s.archive_id IS DISTINCT FROM o.target_archive_id
               WHEN o.status IN ('COMPENSATED','APPROVED','PROPOSED') THEN s.archive_id IS NOT NULL
               ELSE false END AS link_mismatch,
           o.id IS NOT NULL AND (
               e.action IS DISTINCT FROM o.status
               OR (o.status IN ('APPLIED','VERIFIED') AND e.after_archive_id IS DISTINCT FROM o.target_archive_id)
               OR (o.status='COMPENSATED' AND (e.before_archive_id IS DISTINCT FROM o.target_archive_id
                                               OR e.after_archive_id IS NOT NULL))
           ) AS event_mismatch,
           o.id IS NOT NULL AND (
               h.invalid OR h.actions IS NULL OR NOT CASE o.status
                   WHEN 'PROPOSED' THEN h.actions='PROPOSED'
                   WHEN 'APPROVED' THEN h.actions='PROPOSED,APPROVED'
                   WHEN 'APPLIED' THEN h.actions='PROPOSED,APPROVED,APPLIED'
                   WHEN 'VERIFIED' THEN h.actions='PROPOSED,APPROVED,APPLIED,VERIFIED'
                   WHEN 'COMPENSATED' THEN h.actions IN ('PROPOSED,APPROVED,APPLIED,COMPENSATED',
                                                        'PROPOSED,APPROVED,APPLIED,VERIFIED,COMPENSATED')
                   WHEN 'CANCELLED' THEN h.actions=CASE WHEN o.approved_by IS NULL
                       THEN 'PROPOSED,CANCELLED' ELSE 'PROPOSED,APPROVED,CANCELLED' END
                   ELSE false END
           ) AS history_mismatch
    FROM page p
    LEFT JOIN app.mr_scan s ON s.id=p.scan_id
    LEFT JOIN LATERAL (
        SELECT id,status,target_archive_id,proposed_by,approved_by FROM app.mrr_data_quality_repair_order
        WHERE census_job_id=p.job_id AND scan_id=p.scan_id
        ORDER BY id DESC LIMIT 1
    ) o ON true
    LEFT JOIN LATERAL (
        SELECT action,before_archive_id,after_archive_id FROM app.mrr_data_quality_repair_event
        WHERE order_id=o.id ORDER BY id DESC LIMIT 1
    ) e ON true
    -- Five events at most in this workflow. A sixth is sufficient to flag excess history.
    LEFT JOIN LATERAL (
        SELECT string_agg(v.action,',' ORDER BY v.id) AS actions,
               bool_or(
                   v.before_archive_id IS DISTINCT FROM
                       CASE WHEN v.action IN ('VERIFIED','COMPENSATED') THEN o.target_archive_id END
                   OR v.after_archive_id IS DISTINCT FROM
                       CASE WHEN v.action IN ('APPLIED','VERIFIED') THEN o.target_archive_id END
                   OR CASE
                       WHEN v.action='PROPOSED' THEN v.actor_id<>o.proposed_by
                       WHEN v.action IN ('APPROVED','APPLIED','COMPENSATED')
                           THEN v.actor_id IS DISTINCT FROM o.approved_by
                       WHEN v.action='CANCELLED'
                           THEN v.actor_id<>o.proposed_by AND v.actor_id IS DISTINCT FROM o.approved_by
                       ELSE false END
               ) AS invalid
        FROM (
            SELECT id,action,actor_id,before_archive_id,after_archive_id
            FROM app.mrr_data_quality_repair_event WHERE order_id=o.id ORDER BY id LIMIT 6
        ) v
    ) h ON true
    WHERE p.link_state='UNLINKED'
), counts AS (
    SELECT state,count(*) AS n FROM checks GROUP BY state
)
SELECT jsonb_build_object(
    'jobId',:'job_id'::bigint::text,'revision',:'census_revision'::bigint::text,
    'jobCreated',:'census_created','anomalyCount',:'census_anomaly_count'::bigint,
    'upperId',:'census_upper_id'::bigint,
    'lastId',coalesce((SELECT max(scan_id) FROM page),:'after_id'::bigint),
    'issues',(SELECT count(*) FROM page),'unlinkedAtCensus',count(*),
    'states',coalesce((SELECT jsonb_object_agg(state,n) FROM counts),'{}'::jsonb),
    'linkedWithoutOrder',count(*) FILTER (WHERE linked_without_order),
    'missingScan',count(*) FILTER (WHERE missing),
    'linkMismatch',count(*) FILTER (WHERE link_mismatch),
    'eventMismatch',count(*) FILTER (WHERE event_mismatch),
    'historyMismatch',count(*) FILTER (WHERE history_mismatch)
) FROM checks;
COMMIT;
