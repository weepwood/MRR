-- Separate bounded census evidence from the sampled quality-run tables.
-- No scheduler is started by this migration.
CREATE TABLE app.mrr_shelf_census_job (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    start_sjh BIGINT NOT NULL CHECK (start_sjh > 0),
    end_sjh BIGINT NOT NULL CHECK (end_sjh >= start_sjh),
    rule_version INTEGER NOT NULL CHECK (rule_version > 0),
    processed INTEGER NOT NULL DEFAULT 0 CHECK (processed >= 0),
    status VARCHAR(12) NOT NULL DEFAULT 'READY'
        CHECK (status IN ('READY','PAUSED','COMPLETED','CANCELLED')),
    revision BIGINT NOT NULL DEFAULT 0 CHECK (revision >= 0),
    requested_by BIGINT NOT NULL CHECK (requested_by > 0),
    updated_by BIGINT NOT NULL CHECK (updated_by > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CHECK (end_sjh::numeric - start_sjh::numeric < 100000),
    CHECK (processed::numeric <= end_sjh::numeric - start_sjh::numeric + 1),
    CHECK ((status = 'COMPLETED') = (processed::numeric = end_sjh::numeric - start_sjh::numeric + 1))
);
CREATE UNIQUE INDEX uq_shelf_census_one_open
    ON app.mrr_shelf_census_job ((true)) WHERE status IN ('READY','PAUSED');

CREATE TABLE app.mrr_shelf_census_observation (
    job_id BIGINT NOT NULL REFERENCES app.mrr_shelf_census_job(id),
    shelf_number BIGINT NOT NULL CHECK (shelf_number > 0),
    allocation_state VARCHAR(20) NOT NULL CHECK (allocation_state IN ('UNKNOWN','ALLOCATED','VACANT','CONFLICT','LIMIT_REACHED')),
    master_state VARCHAR(20) NOT NULL CHECK (master_state IN ('ABSENT','PRESENT','CONFLICT')),
    statistics_state VARCHAR(32) NOT NULL CHECK (statistics_state IN ('LIMIT_REACHED','NO_MATCH_OBSERVED','CODE_CONFLICT','MASTER_UNRESOLVED','LINK_TARGET_CONFLICT','UNLINKED_CANDIDATE','LINKED_MATCH')),
    box_state VARCHAR(32) NOT NULL CHECK (box_state IN ('LIMIT_REACHED','NO_MATCH_OBSERVED','CODE_CONFLICT','MASTER_UNRESOLVED','LINK_TARGET_CONFLICT','UNLINKED_CANDIDATE','LINKED_MATCH')),
    box_exception_observed BOOLEAN NOT NULL,
    patient_state VARCHAR(32) NOT NULL CHECK (patient_state IN ('NOT_CHECKED','BAH_MATCH_OBSERVED','NO_BAH_MATCH_OBSERVED')),
    scan_state VARCHAR(32) NOT NULL CHECK (scan_state IN ('NOT_CHECKED','LINKED_ACTIVE_OBSERVED','NO_LINKED_ACTIVE_OBSERVED')),
    observed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (job_id,shelf_number)
);
COMMENT ON TABLE app.mrr_shelf_census_observation IS '按批次保存的局部观测，不代表全局快照、已确认缺失或自动修复授权';
