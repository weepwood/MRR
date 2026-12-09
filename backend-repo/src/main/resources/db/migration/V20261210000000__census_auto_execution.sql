-- Existing jobs remain manual. No automatic execution on migration.
ALTER TABLE app.mrr_shelf_census_job
    ADD COLUMN auto_run boolean NOT NULL DEFAULT false,
    ADD COLUMN consecutive_failures integer NOT NULL DEFAULT 0 CHECK (consecutive_failures BETWEEN 0 AND 5),
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT '-infinity',
    ADD COLUMN last_failure varchar(32) CHECK (last_failure IN ('OWNER_UNAUTHORIZED','RULE_CHANGED','BATCH_FAILED','BATCH_TIMEOUT'));
ALTER TABLE app.mrr_scan_census_job
    ADD COLUMN auto_run boolean NOT NULL DEFAULT false,
    ADD COLUMN consecutive_failures integer NOT NULL DEFAULT 0 CHECK (consecutive_failures BETWEEN 0 AND 5),
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT '-infinity',
    ADD COLUMN last_failure varchar(32) CHECK (last_failure IN ('OWNER_UNAUTHORIZED','RULE_CHANGED','BATCH_FAILED','BATCH_TIMEOUT'));
