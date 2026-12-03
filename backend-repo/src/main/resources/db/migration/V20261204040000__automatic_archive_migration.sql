-- Automatic migration session + durable per-book history. No scan table rewrite.
ALTER TABLE app.migration_job
    ADD COLUMN pause_requested boolean NOT NULL DEFAULT false,
    ADD COLUMN pause_reason varchar(32);
DROP INDEX app.uk_migration_job_single_active;
CREATE UNIQUE INDEX uk_migration_job_single_active ON app.migration_job ((1))
    WHERE status IN ('pending','running','cancelling','paused');

CREATE TABLE app.migration_archive_record (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    job_id bigint NOT NULL REFERENCES app.migration_job(id),
    archive_id bigint NOT NULL,
    sjh varchar(64) NOT NULL,
    bah varchar(64),
    status varchar(24) NOT NULL DEFAULT 'running'
        CHECK (status IN ('running','paused','completed','partial','failed','cancelled','interrupted')),
    total_count bigint NOT NULL DEFAULT 0,
    migrated_count bigint NOT NULL DEFAULT 0,
    initial_migrated_count bigint NOT NULL DEFAULT 0,
    processed_images bigint NOT NULL DEFAULT 0,
    failed_images bigint NOT NULL DEFAULT 0,
    migrated_bytes bigint NOT NULL DEFAULT 0,
    started_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    ended_at timestamptz,
    completed_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE(job_id, archive_id)
);
CREATE UNIQUE INDEX ux_migration_archive_one_open ON app.migration_archive_record(job_id)
    WHERE status IN ('running','paused');
CREATE INDEX idx_migration_archive_status ON app.migration_archive_record(status,id DESC);
CREATE INDEX idx_migration_archive_sjh ON app.migration_archive_record(app.numeric_code_key(sjh),id DESC);
CREATE INDEX idx_migration_archive_bah ON app.migration_archive_record(app.numeric_code_key(bah),id DESC);
CREATE INDEX idx_migration_archive_completion ON app.migration_archive_record(completed_at) WHERE status='completed';
