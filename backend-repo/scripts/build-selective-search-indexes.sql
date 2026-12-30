-- Optional, PostgreSQL 16. Build only the approved entries, outside transactions.
-- Inspect existing valid/invalid definitions and disk, WAL and replica headroom first.
\set ON_ERROR_STOP on
SET lock_timeout = '5s';
SET statement_timeout = '2h';
CREATE INDEX CONCURRENTLY idx_box_sjh_trgm ON app.mr_archive_box_record USING gin (sjh public.gin_trgm_ops);
CREATE INDEX CONCURRENTLY idx_scan_sjh_trgm ON app.mr_scan USING gin (sjh public.gin_trgm_ops);
CREATE INDEX CONCURRENTLY idx_scan_bah_trgm ON app.mr_scan USING gin (bah public.gin_trgm_ops);
