-- Durable record of an authorized request, not proof that a restart succeeded.
CREATE TABLE app.mrr_backend_restart_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_user_id bigint NOT NULL REFERENCES app.mr_auth_user(id),
    boot_id varchar(36) NOT NULL,
    requested_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
