-- Durable guard deliberately has no expiry or automatic takeover.
CREATE TABLE app.migration_execution_fence (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    owner_token uuid NOT NULL,
    operation varchar(16) NOT NULL CHECK (operation IN ('job','manual','reset')),
    acquired_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    heartbeat_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    backend_pid integer NOT NULL
);
COMMENT ON TABLE app.migration_execution_fence IS 'Durable execution guard; clear only after safe completion or explicit exclusive offline recovery';
