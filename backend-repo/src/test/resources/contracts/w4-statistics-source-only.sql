-- Isolated candidate only. Never apply as a production migration.
-- Statistics owns source facts, not master identity, projection or relationship.
CREATE FUNCTION app.mrr_test_statistics_source_only() RETURNS trigger
LANGUAGE plpgsql SECURITY INVOKER SET search_path = pg_catalog, app AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        -- No delete command is approved, including unlinked legacy anchors.
        RAISE EXCEPTION 'statistics deletion requires review' USING ERRCODE='23514';
    END IF;
    IF TG_OP = 'INSERT' THEN
        IF NEW.archive_id IS NOT NULL THEN
            RAISE EXCEPTION 'statistics relationship requires review' USING ERRCODE='23514';
        END IF;
        RETURN NEW;
    END IF;
    -- Freeze all raw identity corrections, including unlinked rows, until D4/D6.
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.archive_id IS DISTINCT FROM OLD.archive_id
        OR NEW.bah IS DISTINCT FROM OLD.bah OR NEW.sjh IS DISTINCT FROM OLD.sjh THEN
        RAISE EXCEPTION 'statistics relationship requires review' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
DROP TRIGGER trg_mr_statistics_sync_archive ON app.mr_statistics;
CREATE TRIGGER trg_mrr_test_statistics_source_only
BEFORE INSERT OR UPDATE OR DELETE ON app.mr_statistics
FOR EACH ROW EXECUTE FUNCTION app.mrr_test_statistics_source_only();
