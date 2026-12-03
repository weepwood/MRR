-- Nullable for historical jobs: missing observations must not appear as zero.
ALTER TABLE app.migration_job
    ADD COLUMN observed_attempts bigint CHECK (observed_attempts >= 0),
    ADD COLUMN source_read_nanos bigint CHECK (source_read_nanos >= 0),
    ADD COLUMN source_bytes bigint CHECK (source_bytes >= 0),
    ADD COLUMN object_check_nanos bigint CHECK (object_check_nanos >= 0),
    ADD COLUMN put_nanos bigint CHECK (put_nanos >= 0),
    ADD COLUMN put_requested_bytes bigint CHECK (put_requested_bytes >= 0),
    ADD COLUMN put_confirmed_bytes bigint CHECK (put_confirmed_bytes >= 0),
    ADD COLUMN reused_bytes bigint CHECK (reused_bytes >= 0),
    ADD COLUMN database_nanos bigint CHECK (database_nanos >= 0),
    ADD COLUMN rate_wait_nanos bigint CHECK (rate_wait_nanos >= 0);
COMMENT ON COLUMN app.migration_job.source_bytes IS 'Fully materialized source bytes, excludes partial failed reads';
COMMENT ON COLUMN app.migration_job.put_requested_bytes IS 'Logical payload submitted to PUT at application boundary; includes failures, not SDK retry/wire bytes';
COMMENT ON COLUMN app.migration_job.put_confirmed_bytes IS 'Payload bytes of acknowledged successful PUT, excludes conditional 412 reuse and unknown outcomes';
COMMENT ON COLUMN app.migration_job.reused_bytes IS 'Source bytes matched to an existing object, including conditional collision verified reuse';
COMMENT ON COLUMN app.migration_job.database_nanos IS 'Image claim and terminal database calls, including failure settlement and log; excludes scheduler and checkpoint queries';
