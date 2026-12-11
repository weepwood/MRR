-- Test-only additive storage, deliberately NOT a Flyway migration.
CREATE TABLE app.mrr_w2_command(
 operation_id uuid PRIMARY KEY, actor_id bigint NOT NULL CHECK(actor_id>0),
 request_digest char(64) NOT NULL, state text NOT NULL CHECK(state IN ('IN_PROGRESS','REJECTED','COMMITTED')),
 reason text NOT NULL, archive_id bigint,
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
