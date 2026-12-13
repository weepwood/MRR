-- P1.2 additive encounter references; no historical backfill.
ALTER TABLE app.mr_patient
    ADD COLUMN sjh text,
    ADD COLUMN archive_id bigint REFERENCES app.mr_archive(id);
COMMENT ON COLUMN app.mr_patient.sjh IS '来源实际提供的上架号；不得凭候选推断写回';
COMMENT ON COLUMN app.mr_patient.archive_id IS '系统维护的住院病案关联；迁移期允许空值，正式关联待受控确认';
CREATE INDEX idx_mr_patient_sjh_match_key ON app.mr_patient(app.numeric_code_key(sjh));
CREATE INDEX idx_mr_patient_archive_id ON app.mr_patient(archive_id);

CREATE FUNCTION app.archive_patient_reconciliation_v1(p_after_id bigint,p_upper_id bigint,p_batch_size integer)
RETURNS TABLE(source_id bigint,current_archive_id bigint,candidate_archive_id bigint,
    identity_state text,resolution_state text,link_state text,proposal_state text,
    candidate_count_lower_bound integer,peer_count_lower_bound integer,rule_version integer)
LANGUAGE plpgsql STABLE AS $$
BEGIN
    IF p_after_id IS NULL OR p_upper_id IS NULL OR p_after_id>p_upper_id
        OR p_batch_size IS NULL OR p_batch_size NOT BETWEEN 1 AND 1000 THEN
        RAISE EXCEPTION 'invalid patient reconciliation scope' USING ERRCODE='22023';
    END IF;
    RETURN QUERY
    WITH page AS MATERIALIZED (
        SELECT p.id,p.archive_id,p.bah,p.sjh FROM app.mr_patient p
        WHERE p.id>p_after_id AND p.id<=p_upper_id ORDER BY p.id LIMIT p_batch_size
    ), resolved AS MATERIALIZED (
        SELECT p.id,p.archive_id AS linked_id,k.bah_key,k.shelf_key,k.identity_state AS identity,
               r.archive_id AS resolved_id,r.resolution_state AS resolution,r.candidate_count_lower_bound AS candidates
        FROM page p
        CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
        CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah,p.sjh) r
    ), assessed AS (
        SELECT r.*,peers.n,peers.limited,allocation.n AS allocation_n,allocation.states,allocation.vacant
        FROM resolved r
        LEFT JOIN LATERAL (
            WITH bah_rows AS MATERIALIZED (
                SELECT p.id,p.bah,p.sjh FROM app.mr_patient p
                WHERE r.resolved_id IS NOT NULL AND app.numeric_code_key(p.bah)=r.bah_key LIMIT 51
            ), shelf_rows AS MATERIALIZED (
                SELECT p.id FROM app.mr_patient p
                WHERE r.resolved_id IS NOT NULL AND app.numeric_code_key(p.sjh)=r.shelf_key LIMIT 51
            ), linked_rows AS MATERIALIZED (
                SELECT p.id FROM app.mr_patient p
                WHERE p.archive_id=r.resolved_id LIMIT 51
            ), relevant AS (
                SELECT b.id FROM bah_rows b
                CROSS JOIN LATERAL app.archive_identity_key_v1(b.bah,b.sjh) k
                WHERE length(r.bah_key)<8 OR k.identity_state<>'COMPLETE' OR k.shelf_key=r.shelf_key
                UNION SELECT s.id FROM shelf_rows s
                UNION SELECT l.id FROM linked_rows l
            )
            SELECT (SELECT count(*)::integer FROM relevant) AS n,
                   (SELECT count(*)>=51 FROM bah_rows) OR (SELECT count(*)>=51 FROM shelf_rows)
                   OR (SELECT count(*)>=51 FROM linked_rows) AS limited
        ) peers ON r.resolved_id IS NOT NULL
        LEFT JOIN LATERAL (
            SELECT count(*)::integer AS n,count(DISTINCT t.state) AS states,
                   coalesce(bool_or(t.state='VACANT'),false) AS vacant
            FROM (SELECT s.state FROM app.v_mrr_shelf_registration_current s
                  WHERE r.resolved_id IS NOT NULL AND s.shelf_number=r.shelf_key::bigint LIMIT 51) t
        ) allocation ON r.resolved_id IS NOT NULL
    ), decision AS (
        SELECT a.*,
            CASE WHEN a.linked_id IS NULL THEN 'UNLINKED'
                 WHEN a.resolved_id IS NULL THEN 'LINKED_UNVERIFIED'
                 WHEN a.linked_id<>a.resolved_id THEN 'LINKED_WRONG_TARGET'
                 ELSE 'LINKED_MATCH' END AS link,
            CASE WHEN a.resolved_id IS NULL THEN 'REVIEW_REQUIRED'
                 WHEN a.linked_id IS NOT NULL AND a.linked_id<>a.resolved_id THEN 'REVIEW_REQUIRED'
                 WHEN a.limited OR a.allocation_n>=51 THEN 'PATIENT_LIMIT_REACHED'
                 WHEN a.states>1 OR a.vacant THEN 'PATIENT_EVIDENCE_CONFLICT'
                 WHEN a.n<>1 THEN 'PATIENT_MULTIPLE_SOURCES'
                 WHEN a.linked_id=a.resolved_id THEN 'ALREADY_LINKED'
                 ELSE 'PATIENT_LINK_CANDIDATE' END AS proposal
        FROM assessed a
    )
    SELECT d.id::bigint,d.linked_id,
           CASE WHEN d.proposal IN ('PATIENT_LINK_CANDIDATE','ALREADY_LINKED') THEN d.resolved_id END,
           d.identity,d.resolution,d.link,d.proposal,d.candidates,d.n,1
    FROM decision d ORDER BY d.id;
END
$$;
COMMENT ON FUNCTION app.archive_patient_reconciliation_v1(bigint,bigint,integer) IS
'患者住院记录有界只读候选；候选不等于权威或写入授权；缺失证据不证明不存在，不返回患者原始字段';
