-- Last effective worker limit; old jobs are serial.
ALTER TABLE app.migration_job ADD COLUMN image_concurrency integer NOT NULL DEFAULT 1
    CHECK (image_concurrency BETWEEN 1 AND 4);
COMMENT ON COLUMN app.migration_job.image_concurrency IS 'Last effective automatic image worker limit; each book remains isolated';
