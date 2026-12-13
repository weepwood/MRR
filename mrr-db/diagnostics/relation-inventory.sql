-- PostgreSQL 16. Metadata only, no reads of medical rows.
-- Run on the authorized replica in a read-only transaction with a short statement timeout.
-- Partition parents and children are separate rows. Do not add their estimates.
WITH constraints AS (
    SELECT conrelid,
           bool_or(contype = 'p') AS has_primary_key,
           count(*) FILTER (WHERE contype = 'f') AS foreign_keys,
           count(*) FILTER (WHERE contype = 'f' AND NOT convalidated) AS unvalidated_fk,
           string_agg(DISTINCT confrelid::regclass::text, ', ' ORDER BY confrelid::regclass::text)
               FILTER (WHERE contype = 'f') AS references_tables
    FROM pg_catalog.pg_constraint
    GROUP BY conrelid
), indexes AS (
    SELECT indrelid, count(*) AS index_count,
           count(*) FILTER (WHERE NOT indisvalid OR NOT indisready) AS pending_indexes
    FROM pg_catalog.pg_index
    GROUP BY indrelid
)
SELECT c.relname::text AS table_name, c.relkind::text AS kind, c.relispartition AS is_partition,
       CASE WHEN c.reltuples >= 0 THEN c.reltuples::bigint END AS estimated_rows,
       COALESCE(k.has_primary_key, false) AS has_primary_key,
       COALESCE(k.foreign_keys, 0) AS foreign_keys, COALESCE(k.unvalidated_fk, 0) AS unvalidated_fk,
       k.references_tables, COALESCE(i.index_count, 0) AS index_count,
       COALESCE(i.pending_indexes, 0) AS pending_indexes,
       GREATEST(st.last_analyze, st.last_autoanalyze) AS analyzed_at,
       st.n_dead_tup AS estimated_dead_rows
FROM pg_catalog.pg_class c
JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
LEFT JOIN constraints k ON k.conrelid = c.oid
LEFT JOIN indexes i ON i.indrelid = c.oid
LEFT JOIN pg_catalog.pg_stat_all_tables st ON st.relid = c.oid
WHERE n.nspname = 'app' AND c.relkind IN ('r', 'p')
ORDER BY c.relname;
