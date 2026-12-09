-- R1 diagnostic prototype. One bounded page, no business-data writes.
-- Required psql variables: after_id (exclusive), upper_id (inclusive), batch_size.
-- Use a least-privilege read-only role; keep output inside the hospital.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
SET LOCAL lock_timeout = '1s';

SELECT * FROM app.scan_link_census_v1(:'after_id'::bigint, :'upper_id'::bigint, :'batch_size'::integer)
ORDER BY scan_id;

COMMIT;
