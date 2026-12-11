-- Test-only outbox; not a Flyway migration or production scheduler.
CREATE TABLE app.mrr_test_gap_delivery (
 correlation_id varchar(36) NOT NULL REFERENCES app.medical_audit_gap(correlation_id),
 kind text NOT NULL CHECK (kind IN ('OPEN','RECOVERED')),
 notification_id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
 attempts integer NOT NULL DEFAULT 0 CHECK (attempts>=0),
 next_attempt_at timestamptz NOT NULL,
 delivered_at timestamptz,
 PRIMARY KEY(correlation_id,kind)
);
CREATE INDEX mrr_test_gap_delivery_due ON app.mrr_test_gap_delivery(next_attempt_at,notification_id) WHERE delivered_at IS NULL;
