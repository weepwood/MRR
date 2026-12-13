-- Independent operational evidence; never updates the medical event ledger.
CREATE TABLE app.medical_audit_gap (
    correlation_id varchar(36) PRIMARY KEY,
    detected_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    acknowledged_at timestamptz,
    acknowledged_by bigint,
    recovered_at timestamptz,
    CHECK ((acknowledged_at IS NULL) = (acknowledged_by IS NULL)),
    CHECK (acknowledged_by IS NULL OR acknowledged_by > 0)
);
CREATE INDEX idx_medical_audit_gap_open ON app.medical_audit_gap(detected_at,correlation_id) WHERE recovered_at IS NULL;
COMMENT ON TABLE app.medical_audit_gap IS 'Operational gap alert; acknowledgement is not a business result; recovery only observes genuine OUTCOME';
