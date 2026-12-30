-- Historical jobs cannot prove their creation-time membership. Never reconstruct it from live data.
SET LOCAL lock_timeout = '5s';
ALTER TABLE app.archive_export_job
    ADD COLUMN source_revision varchar(64)
        CHECK (source_revision IS NULL OR source_revision ~ '^[0-9a-f]{64}$');
COMMENT ON COLUMN app.archive_export_job.source_revision IS
    'Creation-time source snapshot for delivery validation. NULL requires a new export.';
