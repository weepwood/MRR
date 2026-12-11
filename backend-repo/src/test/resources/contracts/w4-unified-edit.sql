-- Test-only generic source command ledger; W2 create-master claim semantics are not reused as source identities.
CREATE TABLE app.mrr_test_w4_edit_revision(
 family text NOT NULL CHECK(family IN ('SCAN','BOX','PATIENT')), source_id bigint NOT NULL,
 revision bigint NOT NULL DEFAULT 0 CHECK(revision>=0), PRIMARY KEY(family,source_id));
CREATE TABLE app.mrr_test_w4_edit_command(
 operation_id uuid PRIMARY KEY, actor_id bigint NOT NULL, digest char(64) NOT NULL,
 state text NOT NULL CHECK(state IN ('IN_PROGRESS','REJECTED','COMMITTED')),
 reason text NOT NULL);
CREATE TABLE app.mrr_test_w4_edit_event(
 operation_id uuid NOT NULL REFERENCES app.mrr_test_w4_edit_command,
 phase text NOT NULL, observation text NOT NULL,
 PRIMARY KEY(operation_id,phase),
 CHECK((phase='INTENT' AND observation='ADMITTED') OR
       (phase='OUTCOME' AND observation IN ('COMMITTED','REJECTED'))));
