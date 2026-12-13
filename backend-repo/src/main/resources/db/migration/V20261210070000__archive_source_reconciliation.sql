-- M2: read-only reconciliation. Never change business data.
CREATE FUNCTION app.archive_statistics_field_states_v1(s app.mr_statistics,a app.mr_archive)
RETURNS jsonb LANGUAGE sql STABLE AS $$
SELECT jsonb_object_agg(field,
    CASE WHEN NOT valid THEN 'INVALID_SOURCE'
         WHEN source_value IS NULL AND master_value IS NULL THEN 'BOTH_EMPTY'
         WHEN source_value IS NULL THEN 'SOURCE_EMPTY'
         WHEN master_value IS NULL THEN 'MASTER_EMPTY'
         WHEN source_value=master_value THEN 'MATCH'
         ELSE 'DIFFERENT' END)
FROM (VALUES
    ('patient_id',nullif(btrim(s.patientid),''),nullif(btrim(a.patient_id),''),coalesce(length(btrim(s.patientid))<=64,true)),
    ('patient_name',nullif(btrim(s.patientname),''),nullif(btrim(a.patient_name),''),coalesce(length(btrim(s.patientname))<=100,true)),
    ('inpatient_department',nullif(btrim(s.inpatientdepartment),''),nullif(btrim(a.inpatient_department),''),coalesce(length(btrim(s.inpatientdepartment))<=100,true)),
    ('device_id',nullif(btrim(s.cid),''),nullif(btrim(a.device_id),''),coalesce(length(btrim(s.cid))<=64,true)),
    ('operator_no',nullif(btrim(s.openerno),''),nullif(btrim(a.operator_no),''),coalesce(length(btrim(s.openerno))<=64,true)),
    ('archive_type',nullif(btrim(s.type),''),nullif(btrim(a.archive_type),''),coalesce(length(btrim(s.type))<=64,true)),
    ('archive_date',app.try_parse_date(s.date)::text,a.archive_date::text,
        nullif(btrim(s.date),'') IS NULL OR app.try_parse_date(s.date) IS NOT NULL),
    ('discharge_date',app.try_parse_date(s.dischargedate)::text,a.discharge_date::text,
        nullif(btrim(s.dischargedate),'') IS NULL OR app.try_parse_date(s.dischargedate) IS NOT NULL),
    ('page_count',s.pages::text,a.page_count::text,coalesce(s.pages>=0,true))
) fields(field,source_value,master_value,valid)
$$;

CREATE FUNCTION app.archive_source_reconciliation_v1(p_kind text,p_after_id bigint,p_upper_id bigint,p_batch_size integer)
RETURNS TABLE(source_id bigint,current_archive_id bigint,candidate_archive_id bigint,
    identity_state text,resolution_state text,link_state text,proposal_state text,
    candidate_count_lower_bound integer,candidate_field_states jsonb,rule_version integer)
LANGUAGE plpgsql STABLE AS $$
BEGIN
    IF p_kind IS NULL OR p_kind NOT IN ('STATISTICS','BOX') OR p_after_id IS NULL
        OR p_upper_id IS NULL OR p_batch_size IS NULL OR p_batch_size NOT BETWEEN 1 AND 1000 THEN
        RAISE EXCEPTION 'invalid source reconciliation scope' USING ERRCODE='22023';
    END IF;
    RETURN QUERY
    WITH page AS MATERIALIZED (
        (SELECT s.id::bigint AS entity_id,s.archive_id AS linked_id,s.bah,s.sjh,s AS statistics_row
         FROM app.mr_statistics s WHERE p_kind='STATISTICS' AND s.id>p_after_id AND s.id<=p_upper_id
         ORDER BY s.id LIMIT p_batch_size)
        UNION ALL
        (SELECT b.id,b.archive_id,b.bah::text,b.sjh::text,NULL::app.mr_statistics
         FROM app.mr_archive_box_record b WHERE p_kind='BOX' AND b.id>p_after_id AND b.id<=p_upper_id
         ORDER BY b.id LIMIT p_batch_size)
    )
    SELECT p.entity_id,p.linked_id,r.archive_id,k.identity_state,r.resolution_state,
        CASE WHEN p.linked_id IS NULL THEN 'UNLINKED'
             WHEN linked.id IS NULL THEN 'ORPHAN'
             WHEN r.resolution_state='UNIQUE_MATCH' AND p.linked_id=r.archive_id THEN 'LINKED_MATCH'
             WHEN r.resolution_state='UNIQUE_MATCH' THEN 'LINKED_WRONG_TARGET'
             ELSE 'LINKED_UNVERIFIED' END,
        CASE WHEN r.resolution_state='UNIQUE_MATCH' AND p.linked_id IS NULL THEN 'LINK_CANDIDATE'
             WHEN r.resolution_state='UNIQUE_MATCH' AND p.linked_id=r.archive_id THEN 'ALREADY_LINKED'
             WHEN p.linked_id IS NULL AND k.identity_state='COMPLETE' AND r.resolution_state='NO_MATCH'
                  THEN 'MASTER_CANDIDATE_REVIEW'
             ELSE 'REVIEW_REQUIRED' END,
        r.candidate_count_lower_bound,
        CASE WHEN p_kind='STATISTICS' AND candidate.id IS NOT NULL
             THEN app.archive_statistics_field_states_v1(p.statistics_row,candidate) END,
        r.rule_version
    FROM page p
    CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
    CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah,p.sjh) r
    LEFT JOIN app.mr_archive linked ON linked.id=p.linked_id
    LEFT JOIN app.mr_archive candidate ON candidate.id=r.archive_id
    ORDER BY p.entity_id;
END
$$;

CREATE FUNCTION app.archive_statistics_support_v1(p_archive_id bigint)
RETURNS TABLE(master_id bigint,support_state text,linked_count_lower_bound integer,
    consistent_source_count_lower_bound integer,supporting_source_count_lower_bound integer)
LANGUAGE sql STABLE AS $$
WITH master AS MATERIALIZED (
    SELECT a.*, (nullif(btrim(a.patient_id),'') IS NOT NULL OR nullif(btrim(a.patient_name),'') IS NOT NULL
        OR nullif(btrim(a.inpatient_department),'') IS NOT NULL OR nullif(btrim(a.device_id),'') IS NOT NULL
        OR nullif(btrim(a.operator_no),'') IS NOT NULL OR nullif(btrim(a.archive_type),'') IS NOT NULL
        OR a.archive_date IS NOT NULL OR a.discharge_date IS NOT NULL OR a.page_count IS NOT NULL) AS has_metadata
    FROM app.mr_archive a WHERE a.id=p_archive_id
), sources AS MATERIALIZED (
    SELECT s FROM app.mr_statistics s WHERE s.archive_id=p_archive_id LIMIT 51
), checked AS (
    SELECT r.archive_id=m.id AS consistent,
        NOT EXISTS (SELECT 1 FROM jsonb_each_text(app.archive_statistics_field_states_v1(s.s,a))
                    WHERE value NOT IN ('MATCH','BOTH_EMPTY','MASTER_EMPTY')) AS supports
    FROM sources s CROSS JOIN master m JOIN app.mr_archive a ON a.id=m.id
    CROSS JOIN LATERAL app.resolve_archive_identity_v1((s.s).bah,(s.s).sjh) r
), counts AS (
    SELECT count(*)::integer n,count(*) FILTER (WHERE consistent)::integer c,
           count(*) FILTER (WHERE consistent AND supports)::integer supported FROM checked
)
SELECT m.id,CASE WHEN c.n>=51 THEN 'LIMIT_REACHED'
                WHEN NOT m.has_metadata THEN 'NO_MASTER_METADATA'
                WHEN c.n=0 THEN 'NO_LINKED_STATISTICS'
                WHEN c.c=0 THEN 'NO_IDENTITY_CONSISTENT_SOURCE'
                WHEN c.supported>0 THEN 'SINGLE_SOURCE_SUPPORT_OBSERVED'
                ELSE 'NO_SINGLE_SOURCE_SUPPORT_OBSERVED' END,
       c.n,c.c,c.supported
FROM master m CROSS JOIN counts c
$$;
COMMENT ON FUNCTION app.archive_source_reconciliation_v1(text,bigint,bigint,integer) IS
'只读来源差异预览；不返回患者字段值；主档候选需要核实，不授权建档或关联。';
COMMENT ON FUNCTION app.archive_statistics_support_v1(bigint) IS
'只检查当前已关联统计来源最多51行；不支持不证明历史拼接，达到上限不作完整性结论。';
