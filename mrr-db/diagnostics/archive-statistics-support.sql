-- Required psql variable: archive_id. Only current linked statistics, at most 51 records.
BEGIN READ ONLY;
SET LOCAL statement_timeout='10s';
SET LOCAL lock_timeout='1s';
SELECT * FROM app.archive_statistics_support_v1(:'archive_id'::bigint);
COMMIT;
