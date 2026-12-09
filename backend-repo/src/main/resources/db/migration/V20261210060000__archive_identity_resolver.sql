-- M1: additive read-only contract; existing triggers and versioned census remain unchanged.
-- Positive bigint shelf keys are consistent with the shelf registration ledger.
CREATE FUNCTION app.archive_identity_key_v1(p_bah text,p_sjh text)
RETURNS TABLE(bah_key text,shelf_key text,identity_state text)
LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
WITH keys AS (
    SELECT app.numeric_code_key(p_bah) b,app.numeric_code_key(p_sjh) s
), validated AS (
    SELECT *,
      coalesce(b ~ '^[1-9][0-9]*$',false) AS valid_b,
      CASE WHEN s ~ '^[1-9][0-9]{0,18}$'
           THEN s::numeric <= 9223372036854775807 ELSE false END AS valid_s
    FROM keys
)
SELECT b,
    CASE WHEN valid_b AND length(b)<8 AND (s IS NULL OR s=b) THEN b
         WHEN valid_s AND (b IS NULL OR (valid_b AND length(b)>=8)) THEN s END,
    CASE WHEN b IS NOT NULL AND NOT valid_b THEN 'INVALID_CODE'
         WHEN valid_b AND length(b)<8 AND s IS NOT NULL AND s<>b THEN 'CODE_CONFLICT'
         WHEN s IS NOT NULL AND NOT valid_s THEN 'INVALID_CODE'
         WHEN valid_b AND length(b)<8 THEN 'COMPLETE'
         WHEN valid_b AND valid_s THEN 'COMPLETE'
         WHEN b IS NULL AND valid_s THEN 'SHELF_ONLY'
         ELSE 'IDENTITY_INSUFFICIENT' END
FROM validated
$$;

CREATE FUNCTION app.resolve_archive_identity_v1(p_bah text,p_sjh text)
RETURNS TABLE(archive_id bigint,effective_sjh text,resolution_state text,candidate_ids bigint[],candidate_count_lower_bound integer,rule_version integer)
LANGUAGE sql STABLE AS $$
WITH input AS MATERIALIZED (
    SELECT * FROM app.archive_identity_key_v1(p_bah,p_sjh)
), candidates AS MATERIALIZED (
    -- Include contradictory claims and normalized duplicates; never hide them by
    -- filtering invalid master rows out before checking multiplicity.
    (SELECT a.id,a.bah,a.sjh FROM app.mr_archive a,input i
     WHERE i.identity_state IN ('COMPLETE','SHELF_ONLY') AND length(i.shelf_key)<8
       AND app.numeric_code_key(a.bah)=i.shelf_key LIMIT 2)
    UNION
    (SELECT a.id,a.bah,a.sjh FROM app.mr_archive a,input i
     WHERE i.identity_state IN ('COMPLETE','SHELF_ONLY')
       AND app.numeric_code_key(a.sjh)=i.shelf_key LIMIT 2)
), summary AS (
    SELECT count(*)::integer n,coalesce(array_agg(c.id ORDER BY c.id),ARRAY[]::bigint[]) ids,
        bool_or(k.identity_state<>'COMPLETE' OR k.shelf_key IS DISTINCT FROM i.shelf_key
            OR (i.bah_key IS NOT NULL AND k.bah_key IS DISTINCT FROM i.bah_key)) AS conflict
    FROM candidates c CROSS JOIN input i
    CROSS JOIN LATERAL app.archive_identity_key_v1(c.bah,c.sjh) k
), result AS (
    SELECT i.*,s.*,
        CASE WHEN i.identity_state NOT IN ('COMPLETE','SHELF_ONLY') THEN i.identity_state
             WHEN s.n=0 THEN 'NO_MATCH'
             WHEN s.n>1 THEN 'AMBIGUOUS'
             WHEN s.conflict THEN 'CODE_CONFLICT'
             WHEN i.identity_state='SHELF_ONLY' THEN 'SHELF_ONLY_CANDIDATE'
             ELSE 'UNIQUE_MATCH' END AS state
    FROM input i CROSS JOIN summary s
)
SELECT CASE WHEN state='UNIQUE_MATCH' THEN ids[1] END,shelf_key,state,ids,n,1
FROM result
$$;
COMMENT ON FUNCTION app.resolve_archive_identity_v1(text,text) IS
'只读编号候选解析；候选ID最多4个，数量是下界；唯一匹配仅代表编号规则匹配，不代表权威身份或写入授权。';

-- M2 diagnostic entry: keyset page, no global aggregation or data modification.
CREATE FUNCTION app.archive_identity_census_v1(p_after_id bigint,p_upper_id bigint,p_batch_size integer)
RETURNS TABLE(master_id bigint,identity_state text,resolution_state text,candidate_count_lower_bound integer,rule_version integer)
LANGUAGE sql STABLE AS $$
WITH page AS MATERIALIZED (
    SELECT id,bah,sjh FROM app.mr_archive
    WHERE id>p_after_id AND id<=p_upper_id
    ORDER BY id LIMIT least(greatest(coalesce(p_batch_size,1),1),1000)
)
SELECT p.id,k.identity_state,r.resolution_state,r.candidate_count_lower_bound,r.rule_version
FROM page p
CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah,p.sjh) r
ORDER BY p.id
$$;
COMMENT ON FUNCTION app.archive_identity_census_v1(bigint,bigint,integer) IS
'有界主档身份普查，每页最多1000行，候选数为下界，不返回原始编号或患者信息。';
