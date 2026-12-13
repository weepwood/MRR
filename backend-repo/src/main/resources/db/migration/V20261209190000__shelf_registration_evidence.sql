-- Verified shelf-number allocation evidence, independent of medical archive records.
-- Each source retains its own revision chain; conflicting sources are never overwritten.
CREATE TABLE app.mrr_shelf_registration_event (
    shelf_number BIGINT NOT NULL CHECK (shelf_number > 0),
    source_key VARCHAR(64) NOT NULL CHECK (source_key ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    revision INTEGER NOT NULL CHECK (revision > 0),
    state VARCHAR(12) NOT NULL CHECK (state IN ('ALLOCATED','VACANT','REVOKED')),
    previous_revision INTEGER GENERATED ALWAYS AS (CASE WHEN revision > 1 THEN revision - 1 END) STORED,
    previous_state VARCHAR(12),
    evidence_ref VARCHAR(128) NOT NULL CHECK (evidence_ref ~ '^[a-zA-Z0-9][a-zA-Z0-9._:-]{0,127}$'),
    actor_id BIGINT NOT NULL CHECK (actor_id > 0),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (shelf_number, source_key, revision),
    UNIQUE (shelf_number, source_key, revision, state),
    FOREIGN KEY (shelf_number, source_key, previous_revision, previous_state)
        REFERENCES app.mrr_shelf_registration_event (shelf_number, source_key, revision, state),
    CHECK (
        (revision = 1 AND previous_state IS NULL AND state IN ('ALLOCATED','VACANT'))
        OR (revision > 1 AND previous_state IS NOT NULL AND (
            (previous_state IN ('ALLOCATED','VACANT') AND state = 'REVOKED')
            OR (previous_state = 'REVOKED' AND state IN ('ALLOCATED','VACANT'))
        ))
    )
);

-- Keep history intact under ordinary DML; administrative DDL/backup recovery remains separate.
CREATE FUNCTION app.reject_shelf_registration_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'shelf registration evidence is append-only' USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER mrr_shelf_registration_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON app.mrr_shelf_registration_event
    FOR EACH STATEMENT EXECUTE FUNCTION app.reject_shelf_registration_mutation();

-- Filter REVOKED only AFTER selecting the latest revision of each source.
CREATE VIEW app.v_mrr_shelf_registration_current AS
SELECT shelf_number, source_key, revision, state, evidence_ref, actor_id, recorded_at
FROM (
    SELECT DISTINCT ON (shelf_number, source_key)
           shelf_number, source_key, revision, state, evidence_ref, actor_id, recorded_at
    FROM app.mrr_shelf_registration_event
    ORDER BY shelf_number, source_key, revision DESC
) latest
WHERE state <> 'REVOKED';

COMMENT ON TABLE app.mrr_shelf_registration_event IS
    '上架号分配/空号登记证据历史；仅追加，不修改病案数据';
COMMENT ON COLUMN app.mrr_shelf_registration_event.evidence_ref IS
    '不含病案号、姓名或证件号的受控证据引用，禁止保存原始文档内容';
COMMENT ON VIEW app.v_mrr_shelf_registration_current IS
    '每个上架号及来源的当前有效登记，保留不同来源间的冲突';
