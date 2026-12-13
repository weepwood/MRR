-- Evidence metadata is a human attestation, not proof that an external artifact is genuine.
CREATE TABLE app.mrr_shelf_evidence (
    evidence_ref VARCHAR(128) PRIMARY KEY CHECK (evidence_ref ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'),
    shelf_number BIGINT NOT NULL CHECK (shelf_number > 0),
    source_key VARCHAR(64) NOT NULL CHECK (source_key ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    revision INTEGER NOT NULL CHECK (revision > 0),
    state VARCHAR(12) NOT NULL CHECK (state IN ('ALLOCATED','VACANT','REVOKED')),
    artifact_ref UUID NOT NULL,
    artifact_sha256 VARCHAR(64) NOT NULL CHECK (artifact_sha256 ~ '^[0-9a-f]{64}$'),
    attested_by BIGINT NOT NULL CHECK (attested_by > 0),
    attested_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (evidence_ref,shelf_number,source_key,revision,state)
);

CREATE TRIGGER mrr_shelf_evidence_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON app.mrr_shelf_evidence
    FOR EACH STATEMENT EXECUTE FUNCTION app.reject_shelf_registration_mutation();

-- The prior registry migration has not been deployed. Fail closed if an experimental
-- database already contains unbound events; never fabricate proof or discard history.
ALTER TABLE app.mrr_shelf_registration_event
    ADD CONSTRAINT fk_shelf_registration_evidence
    FOREIGN KEY (evidence_ref,shelf_number,source_key,revision,state)
    REFERENCES app.mrr_shelf_evidence (evidence_ref,shelf_number,source_key,revision,state);

COMMENT ON TABLE app.mrr_shelf_evidence IS
    '人工核实的证据元数据；不保存原始医疗文档，不代表外部来源真实性已验证';
