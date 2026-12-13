-- One bounded shelf-number interval against the current mr_archive snapshot.
-- psql inputs: start_sjh/end_sjh (inclusive positive bigint), allocation_json.
-- allocation_json is a trusted, already verified allocation extract, not a registration API.
-- [] means no allocation evidence. Never infer allocation or vacancy from a gap.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
SET LOCAL lock_timeout = '1s';

SELECT (:'start_sjh'::bigint > 0
    AND :'end_sjh'::bigint >= :'start_sjh'::bigint
    AND :'end_sjh'::numeric - :'start_sjh'::numeric < 10000
    AND jsonb_typeof(:'allocation_json'::jsonb) = 'array'
    AND octet_length(:'allocation_json') <= 2000000) AS valid_input
\gset
\if :valid_input
\else
SELECT 'invalid census range or allocation array'::integer;
\endif

SELECT (count(*) <= 10000 AND count(*) FILTER (WHERE
    (jsonb_typeof(e) = 'object'
     AND jsonb_typeof(e->'shelf_number') = 'string'
     AND app.numeric_code_key(e->>'shelf_number') ~ '^[1-9][0-9]{0,18}$'
     AND (length(app.numeric_code_key(e->>'shelf_number')) < 19
          OR app.numeric_code_key(e->>'shelf_number') COLLATE "C" <= '9223372036854775807')
     AND jsonb_typeof(e->'state') = 'string'
     AND e->>'state' IN ('ALLOCATED','VACANT')) IS NOT TRUE) = 0) AS valid_evidence
FROM jsonb_array_elements(:'allocation_json'::jsonb) e
\gset
\if :valid_evidence
\else
SELECT 'invalid allocation evidence'::integer;
\endif

WITH allocation AS MATERIALIZED (
    SELECT app.numeric_code_key(e->>'shelf_number') AS shelf_key,
           CASE WHEN count(DISTINCT e->>'state') > 1 THEN 'CONFLICT'
                ELSE min(e->>'state') END AS allocation_state
    FROM jsonb_array_elements(:'allocation_json'::jsonb) e
    GROUP BY 1
), numbers AS (
    SELECT n AS shelf_number, n::text AS shelf_key
    FROM generate_series(:'start_sjh'::bigint, :'end_sjh'::bigint) n
), observation AS (
    SELECT n.shelf_number, coalesce(a.allocation_state,'UNKNOWN') AS allocation_state,
           CASE WHEN c.n = 0 THEN 'ABSENT'
                WHEN c.n > 1 OR c.invalid_identity THEN 'CONFLICT'
                ELSE 'PRESENT' END AS master_state
    FROM numbers n
    LEFT JOIN allocation a USING (shelf_key)
    LEFT JOIN LATERAL (
        SELECT count(*) AS n, bool_or(
            bah_key IS NULL OR bah_key !~ '^[0-9]+$'
            OR (length(bah_key) < 8 AND sjh_key IS NOT NULL AND sjh_key <> bah_key)
        ) AS invalid_identity
        FROM (
            (SELECT m.id, app.numeric_code_key(m.bah) AS bah_key,
                    app.numeric_code_key(m.sjh) AS sjh_key
             FROM app.mr_archive m
             WHERE n.shelf_number < 10000000
               AND app.numeric_code_key(m.bah) = n.shelf_key
             LIMIT 2)
            UNION
            (SELECT m.id, app.numeric_code_key(m.bah) AS bah_key,
                    app.numeric_code_key(m.sjh) AS sjh_key
             FROM app.mr_archive m
             WHERE app.numeric_code_key(m.sjh) = n.shelf_key
             LIMIT 2)
        ) candidates
    ) c ON true
)
SELECT shelf_number, allocation_state, master_state,
       CASE WHEN allocation_state = 'CONFLICT' THEN 'ALLOCATION_CONFLICT'
            WHEN allocation_state = 'VACANT' AND master_state <> 'ABSENT' THEN 'VACANT_MASTER_CONFLICT'
            WHEN master_state = 'CONFLICT' THEN 'MASTER_CONFLICT'
            WHEN allocation_state = 'VACANT' THEN 'VACANT_REGISTERED'
            WHEN allocation_state = 'ALLOCATED' AND master_state = 'ABSENT' THEN 'MASTER_MISSING'
            WHEN allocation_state = 'ALLOCATED' THEN 'MASTER_PRESENT'
            WHEN master_state = 'PRESENT' THEN 'OBSERVED_UNREGISTERED'
            ELSE 'GAP_UNVERIFIED' END AS census_state
FROM observation
ORDER BY shelf_number;

COMMIT;
