-- Veto conflicting writes. Never infer a new owner from a comparison key.
-- Old rows and their original spellings remain untouched, including historical collisions.
SET LOCAL lock_timeout = '5s';

CREATE FUNCTION app.check_archive_master_write()
RETURNS trigger LANGUAGE plpgsql VOLATILE SET search_path = pg_catalog, app AS $$
DECLARE
    old_id bigint;
    shelf text := app.numeric_code_key(NEW.sjh);
    code text := app.numeric_code_key(NEW.bah);
BEGIN
    IF TG_OP = 'UPDATE' THEN
        IF (OLD.bah IS NOT NULL AND OLD.bah IS DISTINCT FROM NEW.bah)
           OR (OLD.sjh IS NOT NULL AND OLD.sjh IS DISTINCT FROM NEW.sjh) THEN
            RAISE EXCEPTION 'Archive identifier change requires review'
                USING ERRCODE='23M01', CONSTRAINT='mrr_archive_write_conflict';
        END IF;
        old_id := OLD.id;
    END IF;

    -- The application already owns this transaction lock for imports and manual writes.
    -- A legacy writer may hold a row lock, so do not queue behind an importer.
    IF current_setting('transaction_isolation') <> 'read committed'
       OR NOT pg_try_advisory_xact_lock(hashtext('mrr.archive.identity.import')) THEN
        RAISE EXCEPTION 'Archive identity cannot be verified in this transaction'
            USING ERRCODE='23M02', CONSTRAINT='mrr_archive_write_conflict';
    END IF;
    IF shelf IS NULL AND code ~ '^[1-9][0-9]{0,6}$' THEN shelf := code; END IF;
    IF shelf IS NULL THEN RETURN NEW; END IF;
    -- Reverse order: a short record number cannot claim an already occupied
    -- implicit shelf by supplying a different explicit shelf.
    IF code ~ '^[1-9][0-9]{0,6}$' AND code <> shelf AND EXISTS (
        SELECT 1 FROM app.mr_archive a WHERE a.id IS DISTINCT FROM old_id
          AND (app.numeric_code_key(a.sjh)=code
            OR (a.sjh IS NULL AND app.numeric_code_key(a.bah)=code))
    ) THEN
        RAISE EXCEPTION 'Implicit archive shelf is already occupied'
            USING ERRCODE='23M01', CONSTRAINT='mrr_archive_write_conflict';
    END IF;

    -- An exact raw shelf may be the INSERT half of an existing UPSERT. The UPDATE
    -- path above still vetoes rewriting it. A missing raw shelf never identifies a row.
    IF EXISTS (
        SELECT 1 FROM app.mr_archive a
        WHERE app.numeric_code_key(a.sjh)=shelf AND a.id IS DISTINCT FROM old_id
          AND (a.sjh IS DISTINCT FROM NEW.sjh
               OR (a.bah IS NOT NULL AND code IS NOT NULL AND app.numeric_code_key(a.bah) IS DISTINCT FROM code))
    ) OR (shelf ~ '^[1-9][0-9]{0,6}$' AND EXISTS (
        SELECT 1 FROM app.mr_archive a
        WHERE app.numeric_code_key(a.bah)=shelf AND a.id IS DISTINCT FROM old_id
          AND (NEW.sjh IS NULL OR a.sjh IS DISTINCT FROM NEW.sjh)
    )) THEN
        RAISE EXCEPTION 'Conflicting archive shelf requires review'
            USING ERRCODE='23M01', CONSTRAINT='mrr_archive_write_conflict';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_mrr_archive_guard_insert BEFORE INSERT ON app.mr_archive
FOR EACH ROW EXECUTE FUNCTION app.check_archive_master_write();
CREATE TRIGGER trg_mrr_archive_guard_update BEFORE UPDATE OF bah, sjh ON app.mr_archive
FOR EACH ROW WHEN (OLD.bah IS DISTINCT FROM NEW.bah OR OLD.sjh IS DISTINCT FROM NEW.sjh)
EXECUTE FUNCTION app.check_archive_master_write();

-- Check the result of the existing BEFORE resolvers. Do not use a normalized
-- match to set archive_id, and never replace an ambiguous owner with MIN(id).
CREATE FUNCTION app.check_archive_source_link()
RETURNS trigger LANGUAGE plpgsql VOLATILE SET search_path = pg_catalog, app AS $$
DECLARE
    raw_shelf text;
    raw_bah text;
    shelf text;
    code text;
BEGIN
    IF TG_OP = 'UPDATE' AND TG_TABLE_NAME = 'mr_statistics'
       AND OLD.archive_id IS NOT NULL AND OLD.archive_id IS DISTINCT FROM NEW.archive_id THEN
        RAISE EXCEPTION 'Statistics owner change requires review'
            USING ERRCODE='23M01', CONSTRAINT='mrr_archive_write_conflict';
    END IF;
    IF NEW.archive_id IS NULL THEN RETURN NEW; END IF;
    IF TG_OP = 'UPDATE' AND TG_TABLE_NAME <> 'mr_statistics'
       AND OLD.archive_id IS NOT DISTINCT FROM NEW.archive_id
       AND OLD.bah IS NOT DISTINCT FROM NEW.bah AND OLD.sjh IS NOT DISTINCT FROM NEW.sjh
    THEN RETURN NEW; END IF;
    SELECT a.sjh,a.bah INTO raw_shelf,raw_bah FROM app.mr_archive a WHERE a.id=NEW.archive_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Missing archive owner'
            USING ERRCODE='23M01', CONSTRAINT='mrr_archive_write_conflict';
    END IF;
    shelf := app.numeric_code_key(raw_shelf);
    code := app.numeric_code_key(raw_bah);
    IF shelf IS NULL AND code ~ '^[1-9][0-9]{0,6}$' THEN shelf := code; END IF;
    IF (app.normalize_medical_record_code(NEW.sjh) IS NOT NULL
           AND app.numeric_code_key(NEW.sjh) IS DISTINCT FROM shelf)
       OR (app.normalize_medical_record_code(NEW.bah) IS NOT NULL AND raw_bah IS NOT NULL
           AND app.numeric_code_key(NEW.bah) IS DISTINCT FROM code)
       OR (shelf IS NOT NULL AND EXISTS (
           SELECT 1 FROM app.mr_archive a
           WHERE app.numeric_code_key(a.sjh)=shelf AND a.id<>NEW.archive_id
       )) OR (shelf ~ '^[1-9][0-9]{0,6}$' AND EXISTS (
           SELECT 1 FROM app.mr_archive a
           WHERE app.numeric_code_key(a.bah)=shelf AND a.id<>NEW.archive_id
       )) THEN
        RAISE EXCEPTION 'Archive source does not identify one consistent owner'
            USING ERRCODE='23M01', CONSTRAINT='mrr_archive_write_conflict';
    END IF;
    RETURN NEW;
END
$$;

-- PostgreSQL orders same-kind triggers by name. Existing trg_* resolvers run first.
CREATE TRIGGER zz_mrr_archive_link BEFORE INSERT OR UPDATE OF bah, sjh, archive_id
ON app.mr_scan FOR EACH ROW EXECUTE FUNCTION app.check_archive_source_link();
CREATE TRIGGER zz_mrr_archive_link BEFORE INSERT OR UPDATE OF bah, sjh, archive_id
ON app.mr_archive_box_record FOR EACH ROW EXECUTE FUNCTION app.check_archive_source_link();
CREATE TRIGGER zz_mrr_archive_link BEFORE INSERT OR UPDATE
ON app.mr_statistics FOR EACH ROW EXECUTE FUNCTION app.check_archive_source_link();
