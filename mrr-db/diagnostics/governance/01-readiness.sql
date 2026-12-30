-- PostgreSQL 16. Inspect one restored, isolated MRR database with a read-only role.
-- Do not paste into a session with an open transaction.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, app;
SET LOCAL statement_timeout = '15s';
SET LOCAL lock_timeout = '1s';
SET LOCAL row_security = off;
WITH required(tbl, cols) AS (VALUES
    ('mr_archive', ARRAY['id','bah','sjh']),
    ('mr_patient', ARRAY['id','bah','sjh','archive_id','idcard']),
    ('mr_statistics', ARRAY['id','bah','sjh','archive_id']),
    ('mr_scan', ARRAY['id','bah','sjh','archive_id','uploadflag']),
    ('mr_archive_box_record', ARRAY['id','bah','sjh','archive_id','status'])
), checks(item, ok) AS (
    SELECT 'postgresql_16', current_setting('server_version_num')::int / 10000 = 16
    UNION ALL SELECT 'read_only', current_setting('transaction_read_only') = 'on'
    UNION ALL SELECT 'non_admin_role', NOT rolsuper AND NOT rolbypassrls FROM pg_roles WHERE rolname = current_user
    UNION ALL
    SELECT r.tbl, coalesce(c.relkind IN ('r','p') AND NOT row_security_active(c.oid)
       AND NOT has_table_privilege(c.oid, 'INSERT, UPDATE, DELETE, TRUNCATE, TRIGGER')
       AND NOT has_any_column_privilege(c.oid, 'INSERT, UPDATE')
       AND NOT EXISTS (SELECT FROM unnest(r.cols) col WHERE NOT EXISTS (
           SELECT FROM pg_attribute a WHERE a.attrelid=c.oid AND a.attname=col
           AND a.attnum>0 AND NOT a.attisdropped AND has_column_privilege(c.oid,a.attnum,'SELECT'))), false)
    FROM required r LEFT JOIN pg_class c ON c.oid = to_regclass('app.' || r.tbl)
    UNION ALL
    SELECT 'shelf_ledger',coalesce(has_table_privilege(to_regclass('app.v_mrr_shelf_registration_current'),'SELECT'),false)
    UNION ALL
    SELECT fn, coalesce(p.provolatile IN ('i','s') AND NOT p.prosecdef
                        AND has_function_privilege(p.oid,'EXECUTE'), false)
    FROM unnest(ARRAY['app.numeric_code_key(text)','app.archive_identity_key_v1(text,text)',
        'app.resolve_archive_identity_v1(text,text)',
        'app.archive_patient_reconciliation_v1(bigint,bigint,integer)',
        'app.archive_source_reconciliation_v1(text,bigint,bigint,integer)',
        'app.archive_identity_census_v1(bigint,bigint,integer)']) fn
    LEFT JOIN pg_proc p ON p.oid=to_regprocedure(fn)
), foreign_keys AS (
    SELECT r.tbl, f.convalidated, f.oid
    FROM required r
    LEFT JOIN LATERAL (
        SELECT c.oid, c.convalidated FROM pg_constraint c
        JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attname='archive_id' AND NOT a.attisdropped
        JOIN pg_attribute b ON b.attrelid=c.confrelid AND b.attname='id' AND NOT b.attisdropped
        WHERE c.contype='f' AND c.conrelid=to_regclass('app.'||r.tbl)
          AND c.confrelid=to_regclass('app.mr_archive')
          AND c.conkey=ARRAY[a.attnum] AND c.confkey=ARRAY[b.attnum]
        ORDER BY c.convalidated DESC LIMIT 1
    ) f ON true
    WHERE r.tbl <> 'mr_archive'
), safeguards AS (
    SELECT 'fk.'||tbl AS item, CASE
        WHEN oid IS NULL THEN 'REVIEW_MISSING'
        WHEN (SELECT count(*) FROM pg_trigger t WHERE t.tgconstraint=f.oid AND t.tgenabled IN ('O','A'))<4
            THEN 'REVIEW_TRIGGERS'
        WHEN NOT convalidated THEN 'REVIEW_HISTORY'
        ELSE 'OK' END AS result
    FROM foreign_keys f
    UNION ALL
    SELECT 'trigger.'||CASE WHEN v.trg='zz_mrr_archive_link' THEN v.tbl||'.' ELSE '' END||v.trg,
      CASE WHEN EXISTS(
        SELECT FROM pg_trigger t WHERE t.tgrelid=to_regclass('app.'||v.tbl)
           AND t.tgname=v.trg AND t.tgenabled IN ('O','A') AND NOT t.tgisinternal
           AND CASE v.trg
               WHEN 'trg_mrr_archive_guard_insert' THEN t.tgtype=7 AND t.tgfoid=to_regprocedure('app.check_archive_master_write()')
               WHEN 'trg_mrr_archive_guard_update' THEN t.tgtype=19 AND t.tgfoid=to_regprocedure('app.check_archive_master_write()')
               WHEN 'zz_mrr_archive_link' THEN t.tgtype=23 AND t.tgfoid=to_regprocedure('app.check_archive_source_link()')
               ELSE true END
    ) THEN 'OK' ELSE 'REVIEW_TRIGGERS' END
    FROM (VALUES ('mr_scan','trg_mr_scan_resolve_archive'),('mr_statistics','trg_mr_statistics_sync_archive'),
                 ('mr_archive_box_record','trg_archive_box_resolve_archive'),
                 ('mr_archive','trg_mrr_archive_guard_insert'),('mr_archive','trg_mrr_archive_guard_update'),
                 ('mr_scan','zz_mrr_archive_link'),('mr_statistics','zz_mrr_archive_link'),
                 ('mr_archive_box_record','zz_mrr_archive_link')) v(tbl,trg)
    UNION ALL
    SELECT 'patient_unique_archive_id',CASE WHEN EXISTS(
        SELECT FROM pg_index i JOIN pg_attribute a ON a.attrelid=i.indrelid AND a.attnum=i.indkey[0]
        WHERE i.indrelid=to_regclass('app.mr_patient') AND i.indnkeyatts=1 AND a.attname='archive_id'
          AND i.indisunique AND i.indislive AND i.indisvalid AND i.indisready
          AND (i.indpred IS NULL OR pg_get_expr(i.indpred,i.indrelid)='(archive_id IS NOT NULL)')
    ) THEN 'OK' ELSE 'REVIEW_UNIQUENESS' END
)
SELECT item AS check_item, CASE WHEN ok THEN 'OK' ELSE 'STOP' END AS result FROM checks
UNION ALL SELECT item,result FROM safeguards
ORDER BY 2 DESC,1;
COMMIT;
