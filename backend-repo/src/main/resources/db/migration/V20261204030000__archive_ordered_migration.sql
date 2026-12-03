-- Task metadata and a small archive-master index; no scan-table backfill or new large index.
ALTER TABLE app.migration_job
    ADD COLUMN migration_unit varchar(16) NOT NULL DEFAULT 'scan' CHECK (migration_unit IN ('scan','archive')),
    ADD COLUMN archive_plan text,
    ADD COLUMN min_sjh varchar(64),
    ADD COLUMN max_sjh varchar(64),
    ADD COLUMN current_archive_sjh varchar(64),
    ADD COLUMN current_archive_total bigint,
    ADD COLUMN current_archive_migrated bigint,
    ADD COLUMN processed_images bigint,
    ADD COLUMN failed_images bigint;
COMMENT ON COLUMN app.migration_job.total_count IS '计划数量，单位见 migration_unit';
COMMENT ON COLUMN app.migration_job.processed_count IS '已处理数量，逐本模式仅在一本处理结束时递增';
COMMENT ON COLUMN app.migration_job.failed_count IS '失败文件数或未完整迁移病案数，单位见 migration_unit';
COMMENT ON COLUMN app.migration_job.archive_plan IS '创建时确定的病案 ID 及原始上架号顺序，仅内部使用';

-- Match the validated numeric descending plan order on the much smaller master.
CREATE INDEX idx_mr_archive_migration_sjh_desc ON app.mr_archive
    ((CASE WHEN BTRIM(sjh) ~ '^[0-9]+$' THEN BTRIM(sjh)::numeric END) DESC, id DESC)
    WHERE LENGTH(BTRIM(sjh)) >= 4
      AND (CASE WHEN BTRIM(sjh) ~ '^[0-9]+$' THEN BTRIM(sjh)::numeric END) IS NOT NULL;
