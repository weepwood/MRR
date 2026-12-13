-- P1.4-B1: reuse existing order/event lifecycle; patient reviews cannot apply links.
ALTER TABLE app.mrr_data_quality_repair_order
    ADD COLUMN patient_review_ref uuid,
    ADD COLUMN patient_evidence_fingerprint text,
    ADD COLUMN patient_evidence_rule_version integer,
    DROP CONSTRAINT ck_quality_repair_entity,
    DROP CONSTRAINT ck_repair_evidence_origin,
    ADD CONSTRAINT ck_quality_repair_entity CHECK (
        entity_id > 0 AND (
            (entity_type='mr_scan' AND scan_id IS NOT NULL AND entity_id=scan_id)
            OR (entity_type='mr_archive_box_record' AND scan_id IS NULL)
            OR (entity_type='mr_patient' AND scan_id IS NULL AND entity_id<=2147483647)
        )
    ),
    ADD CONSTRAINT ck_repair_evidence_origin CHECK (
        CASE WHEN entity_type='mr_patient' THEN
            issue_id IS NULL AND census_job_id IS NULL AND census_review_event_id IS NULL
            AND patient_review_ref IS NOT NULL
            AND patient_review_ref <> '00000000-0000-0000-0000-000000000000'::uuid
            AND patient_evidence_fingerprint IS NOT NULL
            AND patient_evidence_fingerprint ~ '^[0-9a-f]{64}$'
            AND patient_evidence_rule_version IS NOT NULL
            AND patient_evidence_rule_version=1
        ELSE
            patient_review_ref IS NULL AND patient_evidence_fingerprint IS NULL
            AND patient_evidence_rule_version IS NULL
            AND (
                (issue_id IS NOT NULL AND census_job_id IS NULL AND census_review_event_id IS NULL)
                OR (issue_id IS NULL AND census_job_id IS NOT NULL AND census_review_event_id IS NOT NULL
                    AND entity_type='mr_scan' AND scan_id IS NOT NULL)
            )
        END
    ),
    ADD CONSTRAINT ck_patient_repair_review_only CHECK (
        entity_type<>'mr_patient' OR (
            status IN ('PROPOSED','APPROVED','CANCELLED')
            AND applied_revision IS NULL AND reopened_from IS NULL
        )
    );
COMMENT ON COLUMN app.mrr_data_quality_repair_order.patient_review_ref IS
'内部复核材料的不透明引用；不代表材料真实性或临床权威，当前仅技术复核';
COMMENT ON COLUMN app.mrr_data_quality_repair_order.patient_evidence_fingerprint IS
'内部证据快照指纹，不对外展示或作为授权';
