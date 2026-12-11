-- Test only; extend the earlier isolated outbox, not a production migration.
ALTER TABLE app.mrr_test_gap_delivery ADD COLUMN lease_token uuid, ADD COLUMN lease_until timestamptz,
 ADD CHECK ((lease_token IS NULL)=(lease_until IS NULL)),
 ADD CHECK (delivered_at IS NULL OR lease_token IS NULL);
CREATE TABLE app.mrr_test_gap_receipt (
 notification_id uuid PRIMARY KEY,
 body text NOT NULL,
 received_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
