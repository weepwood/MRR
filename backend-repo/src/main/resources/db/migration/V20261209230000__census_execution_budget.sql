-- Shared pacing checkpoint. Advisory transaction lock protects the execution slot.
CREATE TABLE app.mrr_census_execution_budget (
    singleton BOOLEAN PRIMARY KEY CHECK (singleton),
    next_allowed_at TIMESTAMPTZ NOT NULL DEFAULT '-infinity',
    last_duration_ms INTEGER NOT NULL DEFAULT 0 CHECK (last_duration_ms >= 0)
);
INSERT INTO app.mrr_census_execution_budget(singleton) VALUES (true);
COMMENT ON TABLE app.mrr_census_execution_budget IS '影像与上架号普查共享的批次冷却检查点；不代表数据库实时负载';
