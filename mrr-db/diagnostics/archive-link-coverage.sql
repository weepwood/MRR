-- Fixed master high-water mark. Run on a consistent, authorized replica with both
-- scan numeric cursor indexes and the archive_id indexes verified. Counts overlap.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL statement_timeout='10s';
SET LOCAL lock_timeout='1s';
SELECT 1 / (:'after_id'::bigint <= :'upper_id'::bigint AND :'batch_size'::integer BETWEEN 1 AND 1000)::int AS valid_scope \gset
WITH page AS MATERIALIZED (
    SELECT id,bah,sjh FROM app.mr_archive
    WHERE id > :'after_id'::bigint AND id <= :'upper_id'::bigint
    ORDER BY id LIMIT :'batch_size'::integer
), masters AS MATERIALIZED (
    SELECT p.id,k.bah_key,k.shelf_key,r.archive_id IS NOT DISTINCT FROM p.id AS verified_key
    FROM page p CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
    CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah,p.sjh) r
), observations AS MATERIALIZED (
    SELECT m.id,m.verified_key,
        EXISTS(SELECT 1 FROM app.mr_scan s WHERE s.archive_id=m.id AND s.uploadflag<>0) AS linked,
        outside.unlinked, outside.foreign_owner,
        EXISTS(SELECT 1 FROM app.mr_statistics t CROSS JOIN LATERAL app.archive_identity_key_v1(t.bah,t.sjh) k
               WHERE t.archive_id=m.id AND (k.identity_state<>'COMPLETE' OR k.bah_key IS DISTINCT FROM m.bah_key
                   OR k.shelf_key IS DISTINCT FROM m.shelf_key)) AS stat_mismatch,
        EXISTS(SELECT 1 FROM app.mr_patient t CROSS JOIN LATERAL app.archive_identity_key_v1(t.bah,t.sjh) k
               WHERE t.archive_id=m.id AND (k.identity_state<>'COMPLETE' OR k.bah_key IS DISTINCT FROM m.bah_key
                   OR k.shelf_key IS DISTINCT FROM m.shelf_key)) AS patient_mismatch,
        EXISTS(SELECT 1 FROM app.mr_archive_box_record t CROSS JOIN LATERAL app.archive_identity_key_v1(t.bah,t.sjh) k
               WHERE t.archive_id=m.id AND (k.identity_state<>'COMPLETE' OR k.bah_key IS DISTINCT FROM m.bah_key
                   OR k.shelf_key IS DISTINCT FROM m.shelf_key)) AS box_mismatch
    FROM masters m
    LEFT JOIN LATERAL (
        SELECT bool_or(s.archive_id IS NULL) AS unlinked,
               bool_or(s.archive_id IS NOT NULL) AS foreign_owner
        FROM (
            SELECT archive_id FROM app.mr_scan WHERE m.verified_key AND length(m.bah_key)<8
                AND app.numeric_code_key(bah)=m.bah_key AND uploadflag<>0 AND archive_id IS DISTINCT FROM m.id
            UNION ALL
            -- Low BAH also claims an implicit shelf. An explicit SJH on another
            -- source row is a review signal. bool_or tolerates a hit in both arms.
            SELECT archive_id FROM app.mr_scan WHERE m.verified_key
                AND app.numeric_code_key(sjh)=m.shelf_key AND uploadflag<>0 AND archive_id IS DISTINCT FROM m.id
        ) s
    ) outside ON true
)
SELECT jsonb_build_object(
    'lastId',coalesce(max(id),:'after_id'::bigint)::text,'masters',count(*),
    'identityReview',count(*) FILTER(WHERE NOT verified_key),
    'partial',count(*) FILTER(WHERE linked AND unlinked),
    'foreignOwner',count(*) FILTER(WHERE foreign_owner),
    'statisticsMismatch',count(*) FILTER(WHERE stat_mismatch),
    'patientMismatch',count(*) FILTER(WHERE patient_mismatch),
    'boxMismatch',count(*) FILTER(WHERE box_mismatch)
) FROM observations;
COMMIT;
