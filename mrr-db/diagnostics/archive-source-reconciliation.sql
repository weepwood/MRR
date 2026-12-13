-- Required psql variables: kind (STATISTICS or BOX), after_id, upper_id, batch_size (1..1000).
-- Use a least-privilege read-only role in an authorized environment.
-- Optional summary=1: counts only. The cursor is a source ID, never an archive ID.
\set ON_ERROR_STOP on
\if :{?summary}
\else
\set summary 0
\endif
BEGIN READ ONLY;
SET LOCAL statement_timeout='10s';
SET LOCAL lock_timeout='1s';
SELECT :'summary'::boolean AS summary_mode \gset
\if :summary_mode
SELECT 1 AS valid_scope WHERE :'after_id'::bigint <= :'upper_id'::bigint \gset
WITH page AS MATERIALIZED (
    SELECT source_id,link_state,candidate_field_states
    FROM app.archive_source_reconciliation_v1(:'kind',:'after_id'::bigint,:'upper_id'::bigint,:'batch_size'::integer)
), links AS (
    SELECT link_state,count(*) AS n FROM page GROUP BY link_state
), comparable AS (
    SELECT candidate_field_states FROM page
    WHERE link_state='LINKED_MATCH' AND candidate_field_states IS NOT NULL
), states AS (
    SELECT f.key,f.value,count(*) AS n
    FROM comparable c CROSS JOIN LATERAL jsonb_each_text(c.candidate_field_states) f
    GROUP BY f.key,f.value
), fields AS (
    SELECT key,jsonb_object_agg(value,n) AS counts FROM states GROUP BY key
)
SELECT jsonb_build_object(
    'lastId',coalesce(max(source_id),:'after_id'::bigint)::text,
    'rows',count(*),'compared',(SELECT count(*) FROM comparable),
    'links',coalesce((SELECT jsonb_object_agg(link_state,n) FROM links),'{}'::jsonb),
    'fields',coalesce((SELECT jsonb_object_agg(key,counts) FROM fields),'{}'::jsonb)
) FROM page;
\else
SELECT * FROM app.archive_source_reconciliation_v1(:'kind',:'after_id'::bigint,:'upper_id'::bigint,:'batch_size'::integer)
ORDER BY source_id;
\endif
COMMIT;
