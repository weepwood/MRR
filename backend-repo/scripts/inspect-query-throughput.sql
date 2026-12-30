-- Read-only preflight on a representative PostgreSQL 16 copy. No patient values.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL search_path = pg_catalog;
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '5min';
SELECT current_setting('server_version') AS version, pg_is_in_recovery() AS replica;
WITH wanted(idx) AS (VALUES
    ('idx_stats_calendar_page'), ('idx_box_updated_cursor'), ('idx_patient_missing_date'), ('idx_patient_missing_day'),
    ('idx_box_sjh_trgm'), ('idx_scan_sjh_trgm'), ('idx_scan_bah_trgm'))
SELECT w.idx, i.indisready, i.indisvalid, i.indislive,
       pg_relation_size(i.indexrelid) AS bytes, pg_get_indexdef(i.indexrelid) AS definition
FROM wanted w LEFT JOIN pg_index i ON i.indexrelid = to_regclass('app.' || w.idx)
ORDER BY w.idx;
SELECT c.relname, c.reltuples::bigint AS estimated_rows, pg_table_size(c.oid) AS table_bytes,
       pg_indexes_size(c.oid) AS index_bytes
FROM pg_class c WHERE c.relnamespace = 'app'::regnamespace
AND c.relname IN ('mr_statistics','mr_patient','mr_archive_box_record','mr_scan')
ORDER BY c.relname;
-- Conservative warning for wide text values with an 8 KiB block, not an index-build guarantee.
SELECT count(*) AS wide_rows_to_review
FROM app.mr_statistics
WHERE coalesce(octet_length(date), 0) + coalesce(octet_length(bah), 0) > 2500;
COMMIT;
