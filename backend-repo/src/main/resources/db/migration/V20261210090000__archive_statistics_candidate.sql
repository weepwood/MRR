-- A3: a whole-row candidate, never a confirmed authoritative source.
-- Reuse the identity and cross-source preview rules. No source or master writes.
CREATE FUNCTION app.archive_statistics_candidate_v1(p_archive_id bigint)
RETURNS TABLE(master_id bigint,selection_state text,candidate_statistics_id integer,
    linked_count_lower_bound integer,rule_version integer)
LANGUAGE sql STABLE AS $$
WITH master AS MATERIALIZED (
    SELECT a.id,r.archive_id AS resolved_id,r.resolution_state
    FROM app.mr_archive a
    CROSS JOIN LATERAL app.resolve_archive_identity_v1(a.bah,a.sjh) r
    WHERE a.id=p_archive_id
), linked AS MATERIALIZED (
    SELECT s.id FROM app.mr_statistics s
    WHERE s.archive_id=p_archive_id LIMIT 51
), counts AS (
    SELECT count(*)::integer AS n,min(id) AS only_id FROM linked
), ready AS MATERIALIZED (
    SELECT m.id,c.only_id
    FROM master m CROSS JOIN counts c
    WHERE m.resolution_state='UNIQUE_MATCH' AND m.resolved_id=m.id AND c.n=1
), preview AS MATERIALIZED (
    SELECT r.id,r.only_id,p.candidate_archive_id,p.plan_state,p.statistics_count_lower_bound,
           p.field_action
    FROM ready r
    CROSS JOIN LATERAL app.archive_fusion_preview_v1('STATISTICS',r.only_id::bigint) p
), evidence AS (
    SELECT id,count(*) AS field_count,min(candidate_archive_id) AS candidate_id,
           min(plan_state) AS plan,min(statistics_count_lower_bound) AS observed,
           bool_or(field_action='INVALID_SOURCE_REVIEW') AS invalid
    FROM preview GROUP BY id
), decision AS (
    SELECT m.id,c.n,c.only_id,
           CASE WHEN m.resolution_state<>'UNIQUE_MATCH' OR m.resolved_id IS DISTINCT FROM m.id
                    THEN 'IDENTITY_REVIEW_REQUIRED'
                WHEN c.n>=51 THEN 'LIMIT_REACHED'
                WHEN c.n=0 THEN 'NO_LINKED_STATISTICS'
                WHEN c.n>1 THEN 'MULTIPLE_LINKED_SOURCES'
                WHEN e.field_count IS DISTINCT FROM 9::bigint
                    OR e.candidate_id IS DISTINCT FROM m.id THEN 'IDENTITY_REVIEW_REQUIRED'
                WHEN e.plan='LIMIT_REACHED' THEN 'LIMIT_REACHED'
                WHEN e.plan='EVIDENCE_CONFLICT' THEN 'EVIDENCE_CONFLICT'
                WHEN e.plan IS DISTINCT FROM 'EXISTING_MASTER_REVIEW' THEN 'IDENTITY_REVIEW_REQUIRED'
                WHEN e.observed>1 THEN 'MULTIPLE_OBSERVED_SOURCES'
                WHEN e.observed IS DISTINCT FROM 1 THEN 'IDENTITY_REVIEW_REQUIRED'
                WHEN e.invalid THEN 'INVALID_STATISTICS'
                ELSE 'SINGLE_SOURCE_CANDIDATE' END AS state
    FROM master m CROSS JOIN counts c LEFT JOIN evidence e ON e.id=m.id
)
SELECT id,state,CASE WHEN state='SINGLE_SOURCE_CANDIDATE' THEN only_id END,n,1
FROM decision
$$;
COMMENT ON FUNCTION app.archive_statistics_candidate_v1(bigint) IS
'整行统计来源只读候选；仅限已关联单一来源且通过有界预演检查，不确认权威、不授权写入；无关联来源不表示全局不存在；不返回患者字段。';
