-- Credentials are authenticated ciphertext only; never store plaintext or fingerprints.
CREATE TABLE app.mrr_oss_credential (
    id smallint PRIMARY KEY CHECK (id = 1),
    ciphertext text NOT NULL,
    generation bigint NOT NULL CHECK (generation > 0),
    updated_by bigint NOT NULL REFERENCES app.mr_auth_user(id),
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Separate transactional security audit; it contains no credential content.
CREATE TABLE app.mrr_oss_credential_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_user_id bigint NOT NULL REFERENCES app.mr_auth_user(id),
    event_type varchar(40) NOT NULL CHECK (event_type = 'OSS_CREDENTIAL_UPDATED'),
    occurred_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
