-- Test-only additive storage, deliberately NOT a Flyway migration.
CREATE TABLE app.mrr_w2_command(
 operation_id uuid PRIMARY KEY, actor_id bigint NOT NULL CHECK(actor_id>0),
 request_digest char(64) NOT NULL, state text NOT NULL CHECK(state IN ('IN_PROGRESS','REJECTED','COMMITTED')),
 reason text NOT NULL, archive_id bigint,
 admitted_revision bigint NOT NULL CHECK(admitted_revision>=0),
 CHECK ((state='COMMITTED')=(archive_id IS NOT NULL))
);
CREATE TABLE app.mrr_w2_claim(
 shelf_key text PRIMARY KEY CHECK(shelf_key ~ '^[1-9][0-9]*$'),
 operation_id uuid NOT NULL UNIQUE REFERENCES app.mrr_w2_command(operation_id)
);
CREATE TABLE app.mrr_w2_event(
 operation_id uuid NOT NULL REFERENCES app.mrr_w2_command(operation_id),
 phase text NOT NULL CHECK(phase IN ('INTENT','OUTCOME')),
 observation text NOT NULL,
 observed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(operation_id,phase),
 CHECK ((phase='INTENT' AND observation='ADMITTED') OR (phase='OUTCOME' AND observation IN ('REJECTED','COMMITTED')))
);

CREATE TABLE app.mrr_w3_key(
 shelf_key text PRIMARY KEY CHECK(shelf_key ~ '^[1-9][0-9]*$'),
 revision bigint NOT NULL DEFAULT 0 CHECK(revision>=0)
);
CREATE TABLE app.mrr_w3_gap(
 operation_id uuid PRIMARY KEY REFERENCES app.mrr_w2_command(operation_id),
 detected_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 acknowledged_at timestamptz, acknowledged_by bigint,
 closed_at timestamptz,
 CHECK ((acknowledged_at IS NULL)=(acknowledged_by IS NULL)),
 CHECK (closed_at IS NULL OR acknowledged_at IS NOT NULL)
);
CREATE INDEX mrr_w2_intent_age ON app.mrr_w2_event(observed_at,operation_id) WHERE phase='INTENT';
