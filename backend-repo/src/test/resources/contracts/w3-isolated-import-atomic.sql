-- Test-only batch envelope; no production migration or role change.
CREATE TABLE app.mrr_test_import_batch (
 operation_id uuid PRIMARY KEY, actor_id bigint NOT NULL, source text NOT NULL,
 digest char(64) NOT NULL, state text NOT NULL CHECK(state IN ('IN_PROGRESS','COMMITTED','REJECTED'))
);
CREATE TABLE app.mrr_test_import_event (
 operation_id uuid REFERENCES app.mrr_test_import_batch(operation_id),
 phase text NOT NULL, observation text NOT NULL,
 PRIMARY KEY(operation_id,phase),
 CHECK ((phase='INTENT' AND observation='ADMITTED') OR
 (phase='OUTCOME' AND observation IN ('COMMITTED','REJECTED')))
);
