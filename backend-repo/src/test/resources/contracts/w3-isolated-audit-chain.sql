-- TEST ONLY. Deliberately not Flyway; execute only in guarded synthetic cluster.
-- AFTER INSERT prevents ON CONFLICT DO NOTHING from advancing the chain.
CREATE TABLE app.mrr_test_audit_head (
 ledger text PRIMARY KEY CHECK (ledger IN ('w2','medical')),
 seq bigint NOT NULL CHECK (seq>=0),
 digest text NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$')
)
^^^
INSERT INTO app.mrr_test_audit_head VALUES ('w2',0,repeat('0',64)),('medical',0,repeat('0',64))
^^^
CREATE TABLE app.mrr_test_audit_chain (
 ledger text NOT NULL REFERENCES app.mrr_test_audit_head(ledger),
 seq bigint NOT NULL CHECK (seq>0),
 event_key text NOT NULL,
 previous_digest text NOT NULL CHECK (previous_digest ~ '^[0-9a-f]{64}$'),
 digest text NOT NULL CHECK (digest ~ '^[0-9a-f]{64}$'),
 PRIMARY KEY(ledger,seq), UNIQUE(ledger,event_key)
)
^^^
CREATE FUNCTION app.mrr_test_audit_append() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER
SET search_path=pg_catalog SET timezone='UTC' SET datestyle='ISO, YMD'
AS $body$
DECLARE
 l text; k text; n bigint; prev text; d text; payload jsonb;
BEGIN
 IF TG_TABLE_SCHEMA <> 'app' OR TG_OP <> 'INSERT' THEN
   RAISE EXCEPTION 'Unexpected audit trigger context';
 END IF;
 payload := to_jsonb(NEW);
 CASE TG_TABLE_NAME
   WHEN 'mrr_w2_event' THEN l := 'w2'; k := payload->>'operation_id' || ':' || (payload->>'phase');
   WHEN 'medical_audit_event' THEN l := 'medical'; k := payload->>'event_id';
   ELSE RAISE EXCEPTION 'Unexpected audit table';
 END CASE;
 SELECT seq+1,digest INTO STRICT n,prev FROM app.mrr_test_audit_head WHERE ledger=l FOR UPDATE;
 d := encode(sha256(convert_to(jsonb_build_array('mrr-audit-chain-v1',l,n,prev,payload)::text,'UTF8')),'hex');
 INSERT INTO app.mrr_test_audit_chain(ledger,seq,event_key,previous_digest,digest) VALUES(l,n,k,prev,d);
 UPDATE app.mrr_test_audit_head SET seq=n,digest=d WHERE ledger=l;
 RETURN NEW;
END
$body$
^^^
REVOKE ALL ON FUNCTION app.mrr_test_audit_append() FROM PUBLIC
^^^
CREATE TRIGGER mrr_test_audit_chain_after_insert AFTER INSERT ON app.mrr_w2_event FOR EACH ROW EXECUTE FUNCTION app.mrr_test_audit_append()
^^^
CREATE TRIGGER mrr_test_audit_chain_after_insert AFTER INSERT ON app.medical_audit_event FOR EACH ROW EXECUTE FUNCTION app.mrr_test_audit_append()
^^^
