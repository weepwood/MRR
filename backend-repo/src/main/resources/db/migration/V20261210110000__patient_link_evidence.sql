-- P1.4-A: fail on pre-existing duplicate formal links; never repair by deletion.
CREATE UNIQUE INDEX ux_mr_patient_archive_id ON app.mr_patient(archive_id)
    WHERE archive_id IS NOT NULL;
DROP INDEX app.idx_mr_patient_archive_id;

-- Forward correction of the existing diagnostic contract: low BAH claims the same shelf.
CREATE OR REPLACE FUNCTION app.archive_patient_reconciliation_v1(p_after_id bigint,p_upper_id bigint,p_batch_size integer)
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
            ), implicit_shelf_rows AS MATERIALIZED (
                SELECT p.id FROM app.mr_patient p
                WHERE r.resolved_id IS NOT NULL AND length(r.shelf_key)<8
                  AND app.numeric_code_key(p.bah)=r.shelf_key LIMIT 51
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
                UNION SELECT s.id FROM implicit_shelf_rows s
                UNION SELECT s.id FROM shelf_rows s
                UNION SELECT l.id FROM linked_rows l
            )
            SELECT (SELECT count(*)::integer FROM relevant) AS n,
                   (SELECT count(*)>=51 FROM bah_rows) OR (SELECT count(*)>=51 FROM shelf_rows)
                   OR (SELECT count(*)>=51 FROM implicit_shelf_rows)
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
           d.identity,d.resolution,d.link,d.proposal,d.candidates,d.n,2
    FROM decision d ORDER BY d.id;
END
$$;

-- Internal pre-application snapshot only, not a confirmation or authorization.
CREATE FUNCTION app.archive_patient_link_evidence_v1(p_id integer)
RETURNS TABLE(source_id bigint,candidate_archive_id bigint,evidence_state text,
    evidence_fingerprint text,rule_version integer)
LANGUAGE sql STABLE SET TimeZone = 'UTC' AS $$
WITH candidate AS MATERIALIZED (
    SELECT * FROM app.archive_patient_reconciliation_v1(p_id::bigint-1,p_id::bigint,1)
), identity AS MATERIALIZED (
    SELECT c.source_id,c.candidate_archive_id AS target_id,k.bah_key,k.shelf_key,
           jsonb_build_array(c.rule_version,to_jsonb(p),p.xmin::text,to_jsonb(a),a.xmin::text) AS versions
    FROM candidate c JOIN app.mr_patient p ON p.id=c.source_id
    JOIN app.mr_archive a ON a.id=c.candidate_archive_id
    CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
    WHERE c.proposal_state='PATIENT_LINK_CANDIDATE'
), statistics_ids AS MATERIALIZED (
    (SELECT s.id FROM app.mr_statistics s,identity i WHERE app.numeric_code_key(s.bah)=i.bah_key LIMIT 51)
    UNION
    (SELECT s.id FROM app.mr_statistics s,identity i WHERE length(i.shelf_key)<8
     AND app.numeric_code_key(s.bah)=i.shelf_key LIMIT 51)
    UNION
    (SELECT s.id FROM app.mr_statistics s,identity i WHERE app.numeric_code_key(s.sjh)=i.shelf_key LIMIT 51)
    UNION
    (SELECT s.id FROM app.mr_statistics s,identity i WHERE s.archive_id=i.target_id LIMIT 51)
    LIMIT 51
), box_ids AS MATERIALIZED (
    (SELECT b.id FROM app.mr_archive_box_record b,identity i WHERE app.numeric_code_key(b.bah)=i.bah_key LIMIT 51)
    UNION
    (SELECT b.id FROM app.mr_archive_box_record b,identity i WHERE length(i.shelf_key)<8
     AND app.numeric_code_key(b.bah)=i.shelf_key LIMIT 51)
    UNION
    (SELECT b.id FROM app.mr_archive_box_record b,identity i WHERE app.numeric_code_key(b.sjh)=i.shelf_key LIMIT 51)
    UNION
    (SELECT b.id FROM app.mr_archive_box_record b,identity i WHERE b.archive_id=i.target_id LIMIT 51)
    LIMIT 51
), claims AS MATERIALIZED (
    SELECT 'STATISTICS' AS kind,s.id::bigint AS id,s.bah,s.sjh,s.archive_id,
           jsonb_build_array(to_jsonb(s),s.xmin::text) AS versions
    FROM statistics_ids x JOIN app.mr_statistics s ON s.id=x.id
    UNION ALL
    SELECT 'BOX',b.id,b.bah::text,b.sjh::text,b.archive_id,
           jsonb_build_array(to_jsonb(b),b.xmin::text)
    FROM box_ids x JOIN app.mr_archive_box_record b ON b.id=x.id
), assessed AS (
    SELECT c.*,CASE
        WHEN k.identity_state='COMPLETE' AND k.bah_key=i.bah_key AND k.shelf_key=i.shelf_key
          AND (c.archive_id IS NULL OR c.archive_id=i.target_id) THEN 'CONSISTENT'
        WHEN k.identity_state='SHELF_ONLY' AND k.shelf_key=i.shelf_key
          AND (c.archive_id IS NULL OR c.archive_id=i.target_id) THEN 'SHELF_ONLY'
        WHEN length(i.bah_key)>=8 AND k.identity_state='COMPLETE' AND k.bah_key=i.bah_key
          AND k.shelf_key<>i.shelf_key AND c.archive_id IS DISTINCT FROM i.target_id THEN 'OTHER_ENCOUNTER'
        ELSE 'CONFLICT' END AS claim_state
    FROM claims c CROSS JOIN identity i
    CROSS JOIN LATERAL app.archive_identity_key_v1(c.bah,c.sjh) k
), claim_summary AS (
    SELECT count(*) FILTER(WHERE kind='STATISTICS') AS ns,
           count(*) FILTER(WHERE kind='BOX') AS nb,
           coalesce(bool_or(claim_state='CONFLICT'),false) AS conflicting,
           coalesce(jsonb_agg(jsonb_build_array(kind,id,versions) ORDER BY kind,id),'[]'::jsonb) AS versions
    FROM assessed
), ledger AS MATERIALIZED (
    -- Include latest REVOKED as well as current active entries to detect changed registration.
    SELECT DISTINCT ON (e.source_key) e.*
    FROM app.mrr_shelf_registration_event e,identity i
    WHERE e.shelf_number=i.shelf_key::bigint
    ORDER BY e.source_key,e.revision DESC LIMIT 51
), ledger_summary AS (
    SELECT count(*) AS n,coalesce(jsonb_agg(to_jsonb(e) ORDER BY e.source_key),'[]'::jsonb) AS versions
    FROM ledger e
), decision AS (
    SELECT c.source_id,i.target_id,i.versions AS identity_versions,s.versions AS claim_versions,l.versions AS ledger_versions,
        CASE WHEN c.proposal_state<>'PATIENT_LINK_CANDIDATE' THEN c.proposal_state
             WHEN i.source_id IS NULL THEN 'REVIEW_REQUIRED'
             WHEN s.ns>=51 OR s.nb>=51 OR l.n>=51 THEN 'EVIDENCE_LIMIT_REACHED'
             WHEN s.conflicting THEN 'CROSS_SOURCE_CONFLICT'
             ELSE 'SNAPSHOT_CANDIDATE' END AS state
    FROM candidate c LEFT JOIN identity i ON i.source_id=c.source_id
    CROSS JOIN claim_summary s CROSS JOIN ledger_summary l
)
SELECT d.source_id,CASE WHEN d.state='SNAPSHOT_CANDIDATE' THEN d.target_id END,
       d.state,CASE WHEN d.state='SNAPSHOT_CANDIDATE' THEN
         encode(sha256(convert_to(jsonb_build_array(1,d.identity_versions,d.claim_versions,d.ledger_versions)::text,'UTF8')),'hex')
       END,1
FROM decision d
$$;
REVOKE EXECUTE ON FUNCTION app.archive_patient_link_evidence_v1(integer) FROM PUBLIC;
COMMENT ON FUNCTION app.archive_patient_link_evidence_v1(integer) IS
'仅供内部预关联证据版本比较；不返回原始值，不代表权威确认或授权；不覆盖扫描/HIS；必须在事务围栏内重检，不向客户端暴露摘要';
