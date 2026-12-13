-- Sparse human decisions, not one case row for every anomaly.
CREATE TABLE app.mrr_census_review_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    job_id bigint NOT NULL CHECK(job_id>0),
    scan_id integer,
    shelf_number bigint CHECK(shelf_number>0),
    revision integer NOT NULL CHECK(revision>0),
    status varchar(12) NOT NULL CHECK(status IN ('OPEN','CONFIRMED','DEFERRED')),
    actor_id bigint NOT NULL CHECK(actor_id>0),
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((scan_id IS NOT NULL) <> (shelf_number IS NOT NULL)),
    FOREIGN KEY(job_id,scan_id) REFERENCES app.mrr_scan_census_issue(job_id,scan_id),
    FOREIGN KEY(job_id,shelf_number) REFERENCES app.mrr_shelf_census_observation(job_id,shelf_number)
);
CREATE UNIQUE INDEX uq_census_review_scan_revision ON app.mrr_census_review_event(job_id,scan_id,revision)
    WHERE scan_id IS NOT NULL;
CREATE UNIQUE INDEX uq_census_review_shelf_revision ON app.mrr_census_review_event(job_id,shelf_number,revision)
    WHERE shelf_number IS NOT NULL;
CREATE FUNCTION app.reject_census_review_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'census review events are append-only' USING ERRCODE='55000';
END;
$$;
CREATE TRIGGER census_review_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON app.mrr_census_review_event
    FOR EACH STATEMENT EXECUTE FUNCTION app.reject_census_review_mutation();
COMMENT ON TABLE app.mrr_census_review_event IS '人工历史观测复核，非当前业务事实、已解决证明或修复授权；不同任务不自动合并';
