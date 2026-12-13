-- Human attestations; metadata only, not proof of external clinical authority.
CREATE TABLE app.mrr_patient_review_material (
    id uuid PRIMARY KEY CHECK (id<>'00000000-0000-0000-0000-000000000000'::uuid),
    patient_id bigint NOT NULL CHECK (patient_id BETWEEN 1 AND 2147483647),
    target_archive_id bigint NOT NULL CHECK (target_archive_id>0),
    evidence_fingerprint text NOT NULL CHECK (evidence_fingerprint ~ '^[0-9a-f]{64}$'),
    evidence_rule_version integer NOT NULL CHECK (evidence_rule_version=1),
    artifact_ref uuid NOT NULL CHECK (artifact_ref<>'00000000-0000-0000-0000-000000000000'::uuid),
    artifact_sha256 text NOT NULL CHECK (artifact_sha256 ~ '^[0-9a-f]{64}$'),
    attested_by bigint NOT NULL CHECK (attested_by>0),
    attested_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (id,patient_id,target_archive_id,evidence_fingerprint,evidence_rule_version,attested_by)
);
CREATE TABLE app.mrr_patient_review_revocation (
    material_id uuid PRIMARY KEY REFERENCES app.mrr_patient_review_material(id),
    revoked_by bigint NOT NULL CHECK (revoked_by>0),
    revoked_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE FUNCTION app.reject_patient_review_material_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'patient review material history is append-only' USING ERRCODE='55000';
END
$$;
CREATE TRIGGER mrr_patient_review_material_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON app.mrr_patient_review_material
    FOR EACH STATEMENT EXECUTE FUNCTION app.reject_patient_review_material_mutation();
CREATE TRIGGER mrr_patient_review_revocation_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON app.mrr_patient_review_revocation
    FOR EACH STATEMENT EXECUTE FUNCTION app.reject_patient_review_material_mutation();

-- Existing B1 review rows without material remain historical records, not valid approvals.
ALTER TABLE app.mrr_data_quality_repair_order
    ADD COLUMN patient_material_ref uuid,
    ADD CONSTRAINT ck_patient_material_ref CHECK (
        patient_material_ref IS NULL OR (
            entity_type='mr_patient' AND patient_review_ref IS NOT NULL
            AND patient_material_ref=patient_review_ref
        )
    ),
    ADD CONSTRAINT fk_patient_repair_material FOREIGN KEY (
        patient_material_ref,entity_id,target_archive_id,patient_evidence_fingerprint,
        patient_evidence_rule_version,proposed_by
    ) REFERENCES app.mrr_patient_review_material (
        id,patient_id,target_archive_id,evidence_fingerprint,evidence_rule_version,attested_by
    );

CREATE FUNCTION app.require_patient_repair_material() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='UPDATE' THEN
        IF OLD.entity_type='mr_patient' OR NEW.entity_type='mr_patient' THEN
            IF ROW(OLD.entity_type,OLD.entity_id,OLD.target_archive_id,OLD.patient_review_ref,
                   OLD.patient_material_ref,OLD.patient_evidence_fingerprint,OLD.patient_evidence_rule_version,OLD.proposed_by)
               IS DISTINCT FROM
               ROW(NEW.entity_type,NEW.entity_id,NEW.target_archive_id,NEW.patient_review_ref,
                   NEW.patient_material_ref,NEW.patient_evidence_fingerprint,NEW.patient_evidence_rule_version,NEW.proposed_by) THEN
                RAISE EXCEPTION 'patient repair origin is immutable' USING ERRCODE='23514';
            END IF;
            IF NEW.patient_material_ref IS NULL AND NEW.status<>'CANCELLED' THEN
                RAISE EXCEPTION 'legacy unbound patient review can only be cancelled' USING ERRCODE='23514';
            END IF;
        END IF;
    ELSIF NEW.entity_type='mr_patient' AND NEW.patient_material_ref IS NULL THEN
        RAISE EXCEPTION 'patient repair requires bound material' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER mrr_patient_repair_material_required
    BEFORE INSERT OR UPDATE ON app.mrr_data_quality_repair_order
    FOR EACH ROW EXECUTE FUNCTION app.require_patient_repair_material();
COMMENT ON TABLE app.mrr_patient_review_material IS
'人工复核材料元数据，仅追加；不保存原始患者文档、不证明材料真实性、不授权正式关联';
COMMENT ON TABLE app.mrr_patient_review_revocation IS
'材料撤销历史，仅追加；撤销不覆盖原材料或工单，不直接修改医疗数据';

-- Share one snapshot implementation for pre-link and post-link review.
-- Existing pre-link fingerprint representation is unchanged.
CREATE FUNCTION app.archive_patient_link_snapshot_v1(p_id integer,p_expected_link bigint)
RETURNS TABLE(source_id bigint,candidate_archive_id bigint,evidence_state text,
    evidence_fingerprint text,rule_version integer)
LANGUAGE sql STABLE SET TimeZone = 'UTC' AS $$
WITH candidate AS MATERIALIZED (
    SELECT c.*,
           CASE WHEN p_expected_link IS NULL THEN c.proposal_state='PATIENT_LINK_CANDIDATE'
                ELSE c.proposal_state='ALREADY_LINKED'
                     AND c.current_archive_id=p_expected_link AND c.candidate_archive_id=p_expected_link END AS ready
    FROM app.archive_patient_reconciliation_v1(p_id::bigint-1,p_id::bigint,1) c
), identity AS MATERIALIZED (
    SELECT c.source_id,c.candidate_archive_id AS target_id,k.bah_key,k.shelf_key,
           jsonb_build_array(c.rule_version,to_jsonb(p),p.xmin::text,to_jsonb(a),a.xmin::text) AS versions
    FROM candidate c JOIN app.mr_patient p ON p.id=c.source_id
    JOIN app.mr_archive a ON a.id=c.candidate_archive_id
    CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
    WHERE c.ready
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
        CASE WHEN NOT coalesce(c.ready,false) THEN
                  CASE WHEN p_expected_link IS NULL THEN c.proposal_state
                       ELSE 'LINKED_REVIEW_REQUIRED' END
             WHEN i.source_id IS NULL THEN 'REVIEW_REQUIRED'
             WHEN s.ns>=51 OR s.nb>=51 OR l.n>=51 THEN 'EVIDENCE_LIMIT_REACHED'
             WHEN s.conflicting THEN 'CROSS_SOURCE_CONFLICT'
             ELSE CASE WHEN p_expected_link IS NULL THEN 'SNAPSHOT_CANDIDATE' ELSE 'LINKED_SNAPSHOT_CANDIDATE' END END AS state
    FROM candidate c LEFT JOIN identity i ON i.source_id=c.source_id
    CROSS JOIN claim_summary s CROSS JOIN ledger_summary l
)
SELECT d.source_id,CASE WHEN d.state IN ('SNAPSHOT_CANDIDATE','LINKED_SNAPSHOT_CANDIDATE') THEN d.target_id END,
       d.state,CASE WHEN d.state IN ('SNAPSHOT_CANDIDATE','LINKED_SNAPSHOT_CANDIDATE') THEN
         encode(sha256(convert_to(jsonb_build_array(1,d.identity_versions,d.claim_versions,d.ledger_versions)::text,'UTF8')),'hex')
       END,1
FROM decision d
$$;

REVOKE EXECUTE ON FUNCTION app.archive_patient_link_snapshot_v1(integer,bigint) FROM PUBLIC;
COMMENT ON FUNCTION app.archive_patient_link_snapshot_v1(integer,bigint) IS
'内部关联前后只读证据快照；非空预期关联ID时须为当前唯一正确关联，不是执行或授权';
CREATE OR REPLACE FUNCTION app.archive_patient_link_evidence_v1(p_id integer)
RETURNS TABLE(source_id bigint,candidate_archive_id bigint,evidence_state text,
    evidence_fingerprint text,rule_version integer)
LANGUAGE sql STABLE SET TimeZone = 'UTC' AS $$
    SELECT * FROM app.archive_patient_link_snapshot_v1(p_id,NULL::bigint)
$$;
REVOKE EXECUTE ON FUNCTION app.archive_patient_link_evidence_v1(integer) FROM PUBLIC;
