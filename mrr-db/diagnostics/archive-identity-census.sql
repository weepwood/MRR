-- M2 read-only diagnostic. Required psql variables:
-- after_id (exclusive), upper_id (inclusive), batch_size (1..1000).
-- Capture upper_id separately using the indexed last ID; do not infer totals from ID range.
-- Run with least-privilege read-only role in authorized environment.
BEGIN READ ONLY;
SET LOCAL statement_timeout='10s';
SET LOCAL lock_timeout='1s';
SELECT * FROM app.archive_identity_census_v1(:'after_id'::bigint,:'upper_id'::bigint,:'batch_size'::integer)
ORDER BY master_id;
COMMIT;
