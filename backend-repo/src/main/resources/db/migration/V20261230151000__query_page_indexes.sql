-- Nontransactional. Two indexes may already be present from build-linked-query-indexes.sql.
-- Check readiness below: IF NOT EXISTS alone would accept a failed concurrent build.
-- Compare the PG16 definitions with a stable search path. Never replace a conflicting index.
DO $$
DECLARE
    expected record;
    existing regclass;
BEGIN
    PERFORM set_config('search_path', 'pg_catalog', true);
    FOR expected IN SELECT * FROM (VALUES
        ('idx_stats_calendar_page', 'mr_statistics',
         $key$(app.try_parse_date(replace(date, '.'::text, '-'::text)) DESC, bah, id) INCLUDE (date)$key$),
        ('idx_box_updated_cursor', 'mr_archive_box_record',
         $key$(updated_at DESC, id DESC)$key$),
        ('idx_patient_missing_date', 'mr_patient',
         $key$(COALESCE(ruyuan, app.try_parse_date("left"(btrim(admissiontime), 10))) DESC NULLS LAST, id DESC) WHERE (NULLIF(btrim(idcard), ''::text) IS NULL)$key$)
    ) AS defs(idx, tbl, keys)
    LOOP
        existing := to_regclass('app.' || expected.idx);
        IF existing IS NOT NULL AND NOT EXISTS (
            SELECT FROM pg_index i WHERE i.indexrelid = existing
              AND i.indisvalid AND i.indisready AND i.indislive
              AND pg_get_indexdef(i.indexrelid) =
                  format('CREATE INDEX %I ON app.%I USING btree %s', expected.idx, expected.tbl, expected.keys)
        ) THEN
            RAISE EXCEPTION 'Conflicting or invalid page index: app.%', expected.idx;
        END IF;
    END LOOP;
END
$$;

SET lock_timeout = '5s';
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_stats_calendar_page ON app.mr_statistics
    (app.try_parse_date(replace(date, '.', '-')) DESC, bah, id) INCLUDE (date);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_box_updated_cursor ON app.mr_archive_box_record
    (updated_at DESC, id DESC);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_patient_missing_date ON app.mr_patient
    (coalesce(ruyuan, app.try_parse_date(left(btrim(admissiontime), 10))) DESC NULLS LAST, id DESC)
    WHERE nullif(btrim(idcard), '') IS NULL;
RESET lock_timeout;

DO $$
BEGIN
    IF EXISTS (
        SELECT FROM (VALUES ('idx_stats_calendar_page','mr_statistics'),
                            ('idx_box_updated_cursor','mr_archive_box_record'),
                            ('idx_patient_missing_date','mr_patient')) AS expected(idx, tbl)
        WHERE NOT EXISTS (
            SELECT FROM pg_index i
            WHERE i.indexrelid = to_regclass('app.' || expected.idx)
              AND i.indrelid = to_regclass('app.' || expected.tbl)
              AND i.indisvalid AND i.indisready AND i.indislive
        )
    ) THEN
        RAISE EXCEPTION 'Incomplete page index: inspect app indexes before retrying migration';
    END IF;
END
$$;
