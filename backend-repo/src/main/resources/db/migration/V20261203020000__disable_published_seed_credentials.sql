-- Fingerprints identify the exact already-published BCrypt strings, not passwords.
-- The historical migrations remain immutable; accounts with changed hashes are untouched.
ALTER TABLE app.mr_security_change_audit DROP CONSTRAINT mr_security_change_audit_event_type_check;
ALTER TABLE app.mr_security_change_audit ADD CONSTRAINT mr_security_change_audit_event_type_check
    CHECK (event_type IN (
        'USER_REGISTRATION_SUBMITTED', 'USER_REGISTRATION_APPROVED',
        'USER_REGISTRATION_REJECTED', 'USER_REGISTRATION_REOPENED',
        'USER_CREATED', 'USER_PASSWORD_RESET', 'USER_FIRST_PASSWORD_CHANGED',
        'USER_ROLE_OR_STATUS_CHANGED', 'USER_DISABLED', 'USER_PASSWORD_CHANGED',
        'ROLE_UPDATED', 'SYSTEM_SEED_DISABLED', 'SYSTEM_SEED_BOOTSTRAPPED'
    ));
ALTER TABLE app.mr_security_change_audit DROP CONSTRAINT mr_security_change_audit_check;
ALTER TABLE app.mr_security_change_audit ADD CONSTRAINT mr_security_change_audit_check
    CHECK ((event_type IN ('USER_REGISTRATION_SUBMITTED', 'SYSTEM_SEED_DISABLED', 'SYSTEM_SEED_BOOTSTRAPPED') AND actor_user_id IS NULL)
        OR (event_type NOT IN ('USER_REGISTRATION_SUBMITTED', 'SYSTEM_SEED_DISABLED', 'SYSTEM_SEED_BOOTSTRAPPED') AND actor_user_id IS NOT NULL));

WITH changed AS (
    UPDATE app.mr_auth_user
       SET password_hash = '!mrr-disabled-published-seed-v1!',
           must_change_password = TRUE,
           temporary_password_expires_at = NULL,
           password_version = password_version + 1,
           updated_at = CURRENT_TIMESTAMP
     WHERE username IN ('br_admin', 'admin', 'doctor1', 'nurse1')
       AND encode(sha256(convert_to(password_hash, 'UTF8')), 'hex') IN (
           'bcab21e38755de1bfa5426872b78b35a94c2353f64f9567055787b6bafafd672',
           'd0d597cac16eccf219c4dc389494a736dd4c92ca5376a1cfb36a7867be6557e2',
           '41b87a6ca79514da76a9f1e40f0a07b16b83079eb3ab5cc3ac1d8bb58e550211',
           '6bdbcfbd8a60d6aa7a652113e8183119bafefd0058900d59226b1ceee840764c'
       )
    RETURNING id
)
INSERT INTO app.mr_security_change_audit(event_type, actor_user_id, target_user_id)
SELECT 'SYSTEM_SEED_DISABLED', NULL, id FROM changed;
