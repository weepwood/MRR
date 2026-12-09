-- Read-only M3/M4 preview. All proposals require human verification.
-- Evidence scope: bounded statistics/box claims and current shelf ledger, not scans or HIS.
CREATE FUNCTION app.archive_fusion_preview_v1(p_kind text,p_id bigint)
RETURNS TABLE(source_id bigint,candidate_archive_id bigint,identity_state text,resolution_state text,
    plan_state text,allocation_state text,statistics_count_lower_bound integer,box_count_lower_bound integer,
    conflicting_count_lower_bound integer,shelf_only_count_lower_bound integer,
    field_name text,field_action text,distinct_value_count_lower_bound integer,rule_version integer)
LANGUAGE plpgsql STABLE AS $$
BEGIN
    IF p_kind IS NULL OR p_kind NOT IN ('STATISTICS','BOX') OR p_id IS NULL THEN
        RAISE EXCEPTION 'invalid fusion source' USING ERRCODE='22023';
    END IF;
    RETURN QUERY
    WITH anchor AS MATERIALIZED (
        SELECT s.id::bigint AS entity_id,s.bah,s.sjh,s.archive_id AS linked_id
        FROM app.mr_statistics s WHERE p_kind='STATISTICS' AND s.id=p_id
        UNION ALL
        SELECT b.id,b.bah::text,b.sjh::text,b.archive_id
        FROM app.mr_archive_box_record b WHERE p_kind='BOX' AND b.id=p_id
    ), identity AS MATERIALIZED (
        SELECT a.*,k.bah_key,k.shelf_key,k.identity_state AS key_state,r.archive_id AS target_id,r.resolution_state AS resolve_state
        FROM anchor a
        CROSS JOIN LATERAL app.archive_identity_key_v1(a.bah,a.sjh) k
        CROSS JOIN LATERAL app.resolve_archive_identity_v1(a.bah,a.sjh) r
    ), stats_ids AS MATERIALIZED (
        (SELECT s.id FROM app.mr_statistics s,identity i WHERE i.key_state='COMPLETE'
          AND length(i.shelf_key)<8 AND app.numeric_code_key(s.bah)=i.shelf_key LIMIT 51)
        UNION
        (SELECT s.id FROM app.mr_statistics s,identity i WHERE i.key_state='COMPLETE'
          AND app.numeric_code_key(s.sjh)=i.shelf_key LIMIT 51)
        UNION
        (SELECT s.id FROM app.mr_statistics s,identity i WHERE i.key_state='COMPLETE'
          AND s.archive_id=i.target_id LIMIT 51)
        LIMIT 51
    ), box_ids AS MATERIALIZED (
        (SELECT b.id FROM app.mr_archive_box_record b,identity i WHERE i.key_state='COMPLETE'
          AND length(i.shelf_key)<8 AND app.numeric_code_key(b.bah)=i.shelf_key LIMIT 51)
        UNION
        (SELECT b.id FROM app.mr_archive_box_record b,identity i WHERE i.key_state='COMPLETE'
          AND app.numeric_code_key(b.sjh)=i.shelf_key LIMIT 51)
        UNION
        (SELECT b.id FROM app.mr_archive_box_record b,identity i WHERE i.key_state='COMPLETE'
          AND b.archive_id=i.target_id LIMIT 51)
        LIMIT 51
    ), claims AS MATERIALIZED (
        SELECT 'STATISTICS' AS kind,s.id::bigint AS row_id,s.bah,s.sjh,s.archive_id AS linked_id
        FROM stats_ids x JOIN app.mr_statistics s ON s.id=x.id
        UNION ALL
        SELECT 'BOX',b.id,b.bah::text,b.sjh::text,b.archive_id
        FROM box_ids x JOIN app.mr_archive_box_record b ON b.id=x.id
    ), classified AS MATERIALIZED (
        SELECT c.kind,c.row_id,
            CASE WHEN c.linked_id IS NOT NULL AND c.linked_id IS DISTINCT FROM i.target_id THEN 'CONFLICT'
                 WHEN k.identity_state='SHELF_ONLY' AND k.shelf_key=i.shelf_key THEN 'SHELF_ONLY'
                 WHEN k.identity_state='COMPLETE' AND k.shelf_key=i.shelf_key AND k.bah_key=i.bah_key THEN 'CONSISTENT'
                 ELSE 'CONFLICT' END AS claim_state
        FROM claims c CROSS JOIN identity i
        CROSS JOIN LATERAL app.archive_identity_key_v1(c.bah,c.sjh) k
    ), counts AS (
        SELECT count(*) FILTER(WHERE kind='STATISTICS')::integer AS ns,
               count(*) FILTER(WHERE kind='BOX')::integer AS nb,
               count(*) FILTER(WHERE claim_state='CONFLICT')::integer AS nc,
               count(*) FILTER(WHERE claim_state='SHELF_ONLY')::integer AS nu
        FROM classified
    ), allocation AS (
        SELECT CASE WHEN count(*)>=51 THEN 'LIMIT_REACHED'
                    WHEN count(DISTINCT state)>1 THEN 'CONFLICT'
                    WHEN count(*)=0 THEN 'UNKNOWN' ELSE min(state) END AS state
        FROM (SELECT e.state FROM app.v_mrr_shelf_registration_current e,identity i
              WHERE i.key_state='COMPLETE' AND e.shelf_number=i.shelf_key::bigint LIMIT 51) bounded
    ), decision AS MATERIALIZED (
        SELECT i.*,c.*,a.state AS allocation,
            CASE WHEN i.key_state<>'COMPLETE' OR length(i.bah_key)>64
                       OR i.resolve_state NOT IN ('UNIQUE_MATCH','NO_MATCH') THEN 'IDENTITY_REVIEW_REQUIRED'
                 WHEN c.ns>=51 OR c.nb>=51 OR a.state='LIMIT_REACHED' THEN 'LIMIT_REACHED'
                 WHEN (i.linked_id IS NOT NULL AND i.linked_id IS DISTINCT FROM i.target_id)
                       OR c.nc>0 OR a.state IN ('VACANT','CONFLICT') THEN 'EVIDENCE_CONFLICT'
                 WHEN i.target_id IS NULL THEN 'CREATE_EVIDENCE_REQUIRED'
                 ELSE 'EXISTING_MASTER_REVIEW' END AS plan
        FROM identity i CROSS JOIN counts c CROSS JOIN allocation a
    ), values_by_field AS (
        SELECT v.field,v.val,f.states->>v.field AS state
        FROM classified c JOIN app.mr_statistics s ON c.kind='STATISTICS' AND c.row_id=s.id
        CROSS JOIN decision d
        LEFT JOIN app.mr_archive a ON a.id=d.target_id
        CROSS JOIN LATERAL (SELECT app.archive_statistics_field_states_v1(s,a) AS states) f
        CROSS JOIN LATERAL (VALUES
          ('patient_id',nullif(btrim(s.patientid),'')),
          ('patient_name',nullif(btrim(s.patientname),'')),
          ('inpatient_department',nullif(btrim(s.inpatientdepartment),'')),
          ('device_id',nullif(btrim(s.cid),'')),
          ('operator_no',nullif(btrim(s.openerno),'')),
          ('archive_type',nullif(btrim(s.type),'')),
          ('archive_date',app.try_parse_date(s.date)::text),
          ('discharge_date',app.try_parse_date(s.dischargedate)::text),
          ('page_count',s.pages::text)) v(field,val)
        WHERE c.claim_state='CONSISTENT' AND d.plan IN ('EXISTING_MASTER_REVIEW','CREATE_EVIDENCE_REQUIRED')
    ), field_counts AS (
        SELECT v.field,count(DISTINCT v.val) FILTER(WHERE v.state<>'INVALID_SOURCE')::integer AS n,
            bool_or(v.state='INVALID_SOURCE') AS invalid,
            bool_or(v.state='DIFFERENT') AS different,
            bool_or(v.state='MASTER_EMPTY') AS fill,
            bool_or(v.state='MATCH') AS matched
        FROM values_by_field v GROUP BY v.field
    )
    SELECT d.entity_id,d.target_id,d.key_state,d.resolve_state,d.plan,CASE WHEN d.key_state='COMPLETE' THEN d.allocation ELSE 'NOT_CHECKED' END,
           CASE WHEN d.key_state='COMPLETE' THEN d.ns END,CASE WHEN d.key_state='COMPLETE' THEN d.nb END,
           CASE WHEN d.key_state='COMPLETE' THEN d.nc END,CASE WHEN d.key_state='COMPLETE' THEN d.nu END,
           fields.field,
           CASE WHEN d.plan NOT IN ('EXISTING_MASTER_REVIEW','CREATE_EVIDENCE_REQUIRED') THEN 'BLOCKED'
                WHEN f.invalid THEN 'INVALID_SOURCE_REVIEW'
                WHEN f.n>1 OR f.different THEN 'CONFLICT_REVIEW'
                WHEN f.fill THEN 'FILL_REVIEW'
                WHEN f.matched THEN 'KEEP_MATCH'
                ELSE 'NO_SOURCE_VALUE' END,
           CASE WHEN d.plan IN ('EXISTING_MASTER_REVIEW','CREATE_EVIDENCE_REQUIRED') THEN coalesce(f.n,0) END,1
    FROM decision d
    CROSS JOIN (VALUES ('patient_id'),('patient_name'),('inpatient_department'),('device_id'),('operator_no'),
        ('archive_type'),('archive_date'),('discharge_date'),('page_count')) fields(field)
    LEFT JOIN field_counts f ON f.field=fields.field
    ORDER BY fields.field;
END
$$;
COMMENT ON FUNCTION app.archive_fusion_preview_v1(text,bigint) IS
'只读候选预演；每来源最多51条，登记最多51条；只返回字段状态和计数，任何结果都不是建档、写入或权威身份授权。';
