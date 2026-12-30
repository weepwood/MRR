-- Hospital-only review queue. One page of conflicting shelf groups, no names, codes or documents.
-- Use the last group_no as after_group on the same frozen copy. Group numbers are snapshot-local.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, app;
SET LOCAL row_security = off;
SET LOCAL lock_timeout = '1s';
SET LOCAL statement_timeout = '3min';
WITH params AS (
    SELECT 0::bigint AS after_group, 50 AS page_size
), claims AS MATERIALIZED (
    SELECT p.id,p.archive_id,p.idcard COLLATE "C" AS document,k.shelf_key
    FROM app.mr_patient p CROSS JOIN LATERAL app.archive_identity_key_v1(NULL,p.sjh) k
    WHERE k.shelf_key IS NOT NULL
    UNION ALL
    SELECT p.id,p.archive_id,p.idcard COLLATE "C",app.numeric_code_key(p.bah)
    FROM app.mr_patient p WHERE app.numeric_code_key(p.bah) ~ '^[1-9][0-9]{0,6}$'
      AND app.numeric_code_key(p.bah) IS DISTINCT FROM app.numeric_code_key(p.sjh)
), conflicts AS (
    SELECT row_number() OVER (ORDER BY shelf_key COLLATE "C") AS group_no, count(*) OVER () AS total_groups, shelf_key
    FROM claims WHERE nullif(btrim(document),'') IS NOT NULL
    GROUP BY shelf_key HAVING min(document)<>max(document)
), selected AS (
    SELECT * FROM conflicts WHERE group_no>(SELECT after_group FROM params)
    ORDER BY group_no LIMIT (SELECT page_size FROM params)
)
SELECT s.group_no,c.id::text AS patient_source_id,c.archive_id::text AS current_archive_id,
       CASE WHEN nullif(btrim(c.document),'') IS NULL THEN 'MISSING' ELSE 'PRESENT' END AS document_state,
       s.total_groups, count(*) OVER (PARTITION BY s.group_no) AS group_rows
FROM selected s JOIN claims c USING(shelf_key)
ORDER BY s.group_no,c.id;
COMMIT;
