-- Add retry epochs and durable, explicitly defined processing metrics.
ALTER TABLE app.migration_job
    ADD COLUMN retry_round integer NOT NULL DEFAULT 0 CHECK (retry_round BETWEEN 0 AND 3),
    ADD COLUMN next_retry_at timestamptz,
    ADD COLUMN active_processing_ms bigint NOT NULL DEFAULT 0 CHECK (active_processing_ms >= 0),
    ADD COLUMN processed_bytes bigint NOT NULL DEFAULT 0 CHECK (processed_bytes >= 0),
    ADD COLUMN max_images_per_second integer NOT NULL DEFAULT 0 CHECK (max_images_per_second BETWEEN 0 AND 100);
ALTER TABLE app.migration_archive_record
    ADD COLUMN retry_round integer NOT NULL DEFAULT 0 CHECK (retry_round BETWEEN 0 AND 3);
ALTER TABLE app.migration_archive_record DROP CONSTRAINT migration_archive_record_job_id_archive_id_key;
ALTER TABLE app.migration_archive_record ADD CONSTRAINT uq_migration_archive_round UNIQUE(job_id, archive_id, retry_round);
CREATE INDEX idx_migration_archive_round_cursor ON app.migration_archive_record(job_id,retry_round,id DESC);
COMMENT ON COLUMN app.migration_job.processed_count IS 'Automatic tasks: distinct settled archives, latest outcome; legacy units unchanged';
COMMENT ON COLUMN app.migration_job.failed_count IS 'Automatic tasks: distinct archives with latest incomplete outcome; legacy units unchanged';
COMMENT ON COLUMN app.migration_job.processed_bytes IS 'Confirmed successful processing bytes, including reused verified objects; not wire bytes';
COMMENT ON COLUMN app.migration_job.active_processing_ms IS 'Measured image processing and rate-limit wait time, excluding pauses and retry waits';
