-- 仅用于批准的 PostgreSQL 16 副本窗口，先检查可用空间与既有索引。逐条并发创建，禁止在事务中执行。
\set ON_ERROR_STOP on
SET lock_timeout = '5s';
SET statement_timeout = '2h';
CREATE INDEX CONCURRENTLY idx_patient_group_pair ON app.mr_patient
    (btrim(idcard), btrim(bah)) INCLUDE (idcard, bah)
    WHERE nullif(btrim(idcard), '') IS NOT NULL AND nullif(btrim(bah), '') IS NOT NULL;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_box_updated_cursor ON app.mr_archive_box_record (updated_at DESC, id DESC);
CREATE INDEX CONCURRENTLY idx_stats_bah_trgm ON app.mr_statistics USING gin (bah public.gin_trgm_ops);
CREATE INDEX CONCURRENTLY idx_stats_canonical_totals ON app.mr_statistics
    ((CASE WHEN bah ~ '^[0-9]{1,8}$' THEN lpad(bah,8,'0') ELSE bah END)) INCLUDE (bah,pages);
CREATE INDEX CONCURRENTLY idx_patient_bah_totals ON app.mr_patient (btrim(bah)) INCLUDE (bah)
    WHERE nullif(btrim(bah),'') is not null;
CREATE INDEX CONCURRENTLY idx_box_bah_trgm ON app.mr_archive_box_record USING gin (bah public.gin_trgm_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_stats_calendar_page ON app.mr_statistics (app.try_parse_date(replace(date, '.', '-')) DESC, bah, id) INCLUDE (date);
CREATE INDEX CONCURRENTLY idx_stats_sjh_trgm ON app.mr_statistics USING gin (sjh public.gin_trgm_ops);
CREATE INDEX CONCURRENTLY idx_stats_details_trgm ON app.mr_statistics USING gin ((
    COALESCE(cid, '') || chr(1) || COALESCE(openerno, '') || chr(1) || COALESCE(date, '')
    || chr(1) || COALESCE(type, '') || chr(1) || COALESCE(patientname, '')
    || chr(1) || COALESCE(inpatientdepartment, '') || chr(1) || COALESCE(patientid, '')
    || chr(1) || COALESCE(dischargedate, '')
) public.gin_trgm_ops);
CREATE INDEX CONCURRENTLY idx_box_summary_cover ON app.mr_archive_box_record (box_no, status);
CREATE INDEX CONCURRENTLY idx_patient_search_trgm ON app.mr_patient USING gin (
    bah public.gin_trgm_ops, name public.gin_trgm_ops, idcard public.gin_trgm_ops,
    department public.gin_trgm_ops, bingqu public.gin_trgm_ops, chuangwei public.gin_trgm_ops
);
