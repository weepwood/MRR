-- Required psql variables: kind (STATISTICS or BOX), after_id, upper_id, batch_size (1..1000).
-- Use a least-privilege read-only role in an authorized environment.
BEGIN READ ONLY;
SET LOCAL statement_timeout='10s';
SET LOCAL lock_timeout='1s';
SELECT * FROM app.archive_source_reconciliation_v1(:'kind',:'after_id'::bigint,:'upper_id'::bigint,:'batch_size'::integer)
ORDER BY source_id;
COMMIT;
