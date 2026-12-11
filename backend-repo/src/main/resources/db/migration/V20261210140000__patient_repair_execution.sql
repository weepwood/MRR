-- Patient execution uses its own explicit internal service and feature gate.
ALTER TABLE app.mrr_data_quality_repair_order
    ADD COLUMN patient_applied_fingerprint text,
    DROP CONSTRAINT ck_patient_repair_review_only,
    ADD CONSTRAINT ck_patient_repair_execution CHECK (
        CASE WHEN entity_type='mr_patient' THEN
            reopened_from IS NULL AND (
                (status IN ('PROPOSED','APPROVED','CANCELLED')
                    AND applied_revision IS NULL AND patient_applied_fingerprint IS NULL)
                OR
                (status IN ('APPLIED','VERIFIED','COMPENSATED')
                    AND patient_material_ref IS NOT NULL
                    AND applied_revision IS NOT NULL AND applied_revision ~ '^[0-9]+$'
                    AND patient_applied_fingerprint IS NOT NULL
                    AND patient_applied_fingerprint ~ '^[0-9a-f]{64}$')
            )
        ELSE patient_applied_fingerprint IS NULL END
    );

CREATE FUNCTION app.guard_patient_repair_execution_history() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.entity_type<>'mr_patient' THEN RETURN NEW; END IF;
    IF TG_OP='INSERT' THEN
        IF NEW.status<>'PROPOSED' THEN
            RAISE EXCEPTION 'patient repair must start proposed' USING ERRCODE='23514';
        END IF;
    ELSE
        IF OLD.status IS DISTINCT FROM NEW.status AND NOT (
            (OLD.status='PROPOSED' AND NEW.status IN ('APPROVED','CANCELLED'))
            OR (OLD.status='APPROVED' AND NEW.status IN ('APPLIED','CANCELLED'))
            OR (OLD.status='APPLIED' AND NEW.status IN ('VERIFIED','COMPENSATED'))
            OR (OLD.status='VERIFIED' AND NEW.status='COMPENSATED')
        ) THEN
            RAISE EXCEPTION 'invalid patient repair transition' USING ERRCODE='23514';
        END IF;
        IF OLD.status<>'PROPOSED' AND ROW(OLD.approved_by,OLD.approved_at)
            IS DISTINCT FROM ROW(NEW.approved_by,NEW.approved_at) THEN
            RAISE EXCEPTION 'patient approval history is immutable' USING ERRCODE='23514';
        END IF;
        IF NOT (OLD.status='APPROVED' AND NEW.status='APPLIED')
           AND ROW(OLD.applied_revision,OLD.patient_applied_fingerprint)
               IS DISTINCT FROM ROW(NEW.applied_revision,NEW.patient_applied_fingerprint) THEN
            RAISE EXCEPTION 'patient execution evidence is immutable' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER mrr_patient_repair_execution_history
    BEFORE INSERT OR UPDATE ON app.mrr_data_quality_repair_order
    FOR EACH ROW EXECUTE FUNCTION app.guard_patient_repair_execution_history();
COMMENT ON COLUMN app.mrr_data_quality_repair_order.patient_applied_fingerprint IS
'内部执行后证据快照，复验和补偿比较依据，不对外展示';

-- Independent attempt ledger; no patient payload, material hash or token.
-- Missing OUTCOME is an observable gap, not proof of rollback or success.
CREATE TABLE app.mrr_patient_execution_attempt (
    correlation_id uuid NOT NULL,
    phase text NOT NULL,
    order_id bigint NOT NULL,
    actor_id bigint NOT NULL,
    action text NOT NULL CHECK (action IN ('EXECUTE','VERIFY','COMPENSATE')),
    observation text NOT NULL,
    observed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(correlation_id,phase),
    CHECK ((phase='INTENT' AND observation='ADMITTED')
        OR (phase='OUTCOME' AND observation IN ('COMMITTED','ROLLED_BACK','UNKNOWN')))
);
CREATE INDEX idx_patient_execution_attempt_order ON app.mrr_patient_execution_attempt(order_id,observed_at);
