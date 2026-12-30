#!/usr/bin/env bash
# Starts an isolated PostgreSQL 16 instance; never uses an existing database.
set -euo pipefail
root="$(cd "$(dirname "$0")/../../.." && pwd)"
pgbin="${PGBIN:?Set PGBIN to the PostgreSQL 16 bin directory}"
case "$("$pgbin/postgres" --version)" in
  *" 16."*) ;;
  *) echo "PostgreSQL 16 required" >&2; exit 1;;
esac
source "$(dirname "$0")/local-tmp.sh"
work="$(mktemp -d "$mrr_socket_parent/mrr-census.XXXXXXXX")"
cleanup() {
  "$pgbin/pg_ctl" -D "$work/data" -m immediate stop >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT
"$pgbin/initdb" -D "$work/data" -A trust --no-locale >/dev/null
"$pgbin/pg_ctl" -D "$work/data" -l "$work/postgres.log" -o "-h '' -k $work -p 55439" -w start >/dev/null
base_psql=("$pgbin/psql" -X -h "$work" -p 55439 -d postgres)
psql=("${base_psql[@]}" -v ON_ERROR_STOP=1)
"${psql[@]}" -q -f "$root/mrr-db/diagnostics/tests/scan-link-census-fixture.sql"
"${psql[@]}" -q -f "$root/backend-repo/src/main/resources/db/migration/V20260721122000__add_medical_record_code_match_key.sql"
"${psql[@]}" -q -f "$root/backend-repo/src/main/resources/db/migration/V20261209220000__scan_census_checkpoint.sql"
"${psql[@]}" -q -c 'CREATE ROLE census_reader LOGIN; GRANT USAGE ON SCHEMA app TO census_reader; GRANT SELECT ON app.mr_archive, app.mr_scan TO census_reader;'
before="$("${psql[@]}" -qAtc 'SELECT md5(string_agg(row_to_json(s)::text, chr(10) ORDER BY id)) FROM app.mr_scan s')"
query="$root/mrr-db/diagnostics/scan-link-census.sql"
expected="$root/mrr-db/diagnostics/tests/scan-link-census-expected.tsv"
run_page() {
  "${psql[@]}" -U census_reader -qAt -F $'\t' -v after_id="$1" -v upper_id="$2" -v batch_size="$3" -f "$query"
}
run_summary() {
  "${psql[@]}" -U census_reader -qAt -v summary=1 -v after_id="$1" -v upper_id="$2" -v batch_size="$3" -f "$query"
}
run_summary 0 5 5 > "$work/first-summary.json"
run_summary 5 8 5 > "$work/partial-summary.json"
run_summary 8 8 5 > "$work/empty-summary.json"
python3 - "$work" <<'PY'
import json
import sys
from pathlib import Path

work = Path(sys.argv[1])


def check(name, last_id, scanned_count, expected):
    summary = json.loads((work / f"{name}-summary.json").read_text())
    assert set(summary) == {"lastId", "scannedCount", "states"}, summary
    assert (summary["lastId"], summary["scannedCount"]) == (last_id, scanned_count)
    groups = summary["states"]
    assert all(set(group) == {"linkState", "candidateState", "count"} for group in groups)
    counts = {(row["linkState"], row["candidateState"]): row["count"] for row in groups}
    assert len(counts) == len(groups)
    assert counts == expected, counts


check("first", 5, 5, {
    ("UNLINKED", "UNIQUE_CANDIDATE"): 2,
    ("UNLINKED", "IDENTITY_INSUFFICIENT"): 1,
    ("UNLINKED", "CODE_CONFLICT"): 1,
    ("UNLINKED", "AMBIGUOUS"): 1,
})
check("partial", 8, 3, {
    ("UNLINKED", "NO_CANDIDATE"): 1,
    ("ORPHAN", "UNIQUE_CANDIDATE"): 1,
    ("LINKED_MATCH", "UNIQUE_CANDIDATE"): 1,
})
check("empty", 8, 0, {})
PY
if run_summary "'; DELETE FROM app.mr_scan; --" 15 5 >/dev/null 2>&1; then
  echo "Invalid summary cursor accepted" >&2; exit 1
fi
# Intentionally omit the caller's ON_ERROR_STOP to exercise the script's privacy boundary.
if "${base_psql[@]}" -U census_reader -qAt -v summary=treu -v after_id=0 -v upper_id=5 -v batch_size=5 -f "$query" >"$work/invalid-summary.out" 2>/dev/null; then
  echo "Invalid summary mode accepted" >&2; exit 1
fi
test ! -s "$work/invalid-summary.out"
{ for cursor in 0 5 10 15 20 25; do run_page "$cursor" 30 5; done; } > "$work/actual.tsv"
diff -u "$expected" "$work/actual.tsv"
test -z "$(run_page 30 30 5)"
test "$(run_page 0 15 0 | wc -l | tr -d ' ')" = 1
if run_page "'; DELETE FROM app.mr_scan; --" 15 5 >/dev/null 2>&1; then
  echo "Invalid cursor accepted" >&2; exit 1
fi
test "$("${psql[@]}" -qAtc 'SELECT count(*) FROM app.mr_scan')" = 31
test "$before" = "$("${psql[@]}" -qAtc 'SELECT md5(string_agg(row_to_json(s)::text, chr(10) ORDER BY id)) FROM app.mr_scan s')"
"${psql[@]}" -q -c 'INSERT INTO app.mr_scan SELECT i, NULL, NULL, NULL, 0 FROM generate_series(101,10101) i'
test "$(run_page 100 10101 50000 | wc -l | tr -d ' ')" = 10000
test "$(run_page 10100 10101 50000 | wc -l | tr -d ' ')" = 1
run_summary 100 10101 50000 | python3 -c 'import json,sys; page=json.load(sys.stdin); assert page["scannedCount"] == 10000 and page["lastId"] == 10100'
echo "PASS: 30 classifications, summary groups, cursor coverage, upper bound, empty page, bounded size, invalid input, unchanged source rows (PostgreSQL 16)"

# Page by master (not by scan batch), including files outside the linked set.
"${psql[@]}" -q -f "$root/backend-repo/src/main/resources/db/migration/V20261210060000__archive_identity_resolver.sql"
"${psql[@]}" -q <<'SQL'
ALTER TABLE app.mr_statistics ADD COLUMN archive_id bigint;
ALTER TABLE app.mr_archive_box_record ADD COLUMN archive_id bigint;
ALTER TABLE app.mr_patient ADD COLUMN archive_id bigint, ADD COLUMN sjh text;
INSERT INTO app.mr_statistics VALUES ('10000000','10000002',3);
INSERT INTO app.mr_patient VALUES ('10000000',3,'10000001');
INSERT INTO app.mr_archive_box_record VALUES ('10000000','10000002',3);
GRANT SELECT ON app.mr_statistics,app.mr_patient,app.mr_archive_box_record TO census_reader;
SQL
coverage() {
  "${psql[@]}" -U census_reader -qAt -v after_id="$1" -v upper_id="$2" -v batch_size="$3" \
    -f "$root/mrr-db/diagnostics/archive-link-coverage.sql"
}
coverage 2 11 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d==dict(lastId="3",masters=1,identityReview=0,partial=1,foreignOwner=0,statisticsMismatch=0,patientMismatch=1,boxMismatch=0),d'
"${psql[@]}" -q <<'SQL'
UPDATE app.mr_statistics SET sjh='10000001' WHERE archive_id=3;
UPDATE app.mr_archive_box_record SET sjh='10000001' WHERE archive_id=3;
SQL
coverage 2 3 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["statisticsMismatch"]==1 and d["boxMismatch"]==1,d'
coverage 10 11 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["partial"]==1 and d["foreignOwner"]==1,d'
coverage 3 5 2 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["identityReview"]==2 and d["partial"]==0,d'
coverage 11 11 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["masters"]==0 and d["lastId"]=="11",d'
if coverage 2 11 1001 >/dev/null 2>&1 || coverage 11 2 1 >/dev/null 2>&1; then exit 1; fi
echo "PASS: bounded read-only five-table coverage, partial links, competing owner and ambiguous keys"

# Same isolated database, additional master records and synthetic verified allocation evidence.
"${psql[@]}" -q -f "$root/mrr-db/diagnostics/tests/shelf-number-census-fixture.sql"
shelf_query="$root/mrr-db/diagnostics/shelf-number-census.sql"
allocations='[{"shelf_number":"120","state":"ALLOCATED"},{"shelf_number":"121","state":"VACANT"},{"shelf_number":"123","state":"ALLOCATED"},{"shelf_number":"124","state":"VACANT"},{"shelf_number":"126","state":"VACANT"},{"shelf_number":"000126","state":"ALLOCATED"},{"shelf_number":"127","state":"ALLOCATED"},{"shelf_number":"129","state":"VACANT"},{"shelf_number":"130","state":"ALLOCATED"},{"shelf_number":"132","state":"ALLOCATED"}]'
run_shelf() {
  "${psql[@]}" -U census_reader -qAt -F $'\t' -v start_sjh="$1" -v end_sjh="$2" -v allocation_json="$3" -f "$shelf_query"
}
# Existing fixture has a conflicting master at 123; isolate that evidence from this case.
"${psql[@]}" -q -c "DELETE FROM app.mr_archive WHERE id=10"
master_before="$("${psql[@]}" -qAtc 'SELECT md5(string_agg(row_to_json(a)::text, chr(10) ORDER BY id)) FROM app.mr_archive a')"
{ run_shelf 120 125 "$allocations"; run_shelf 126 132 "$allocations"; } > "$work/shelf.tsv"
diff -u "$root/mrr-db/diagnostics/tests/shelf-number-census-expected.tsv" "$work/shelf.tsv"
test "$(run_shelf 10000001 10000002 '[]' | wc -l | tr -d ' ')" = 2
test "$(run_shelf 9223372036854775807 9223372036854775807 '[]' | wc -l | tr -d ' ')" = 1
for invalid in '[]' '[{"shelf_number":"x","state":"ALLOCATED"}]' '[{"shelf_number":"120","state":"MAYBE"}]' '[{"shelf_number":"120"}]' '{}'; do
  if [[ "$invalid" == '[]' ]]; then
    if run_shelf 1 10001 "$invalid" >/dev/null 2>&1; then echo "Oversized range accepted" >&2; exit 1; fi
    if run_shelf 2 1 "$invalid" >/dev/null 2>&1; then echo "Reversed range accepted" >&2; exit 1; fi
  elif run_shelf 120 132 "$invalid" >/dev/null 2>&1; then
    echo "Invalid allocation evidence accepted" >&2; exit 1
  fi
done
test "$(run_shelf 120 120 '[{"shelf_number":"120","state":"ALLOCATED"},{"shelf_number":"000120","state":"ALLOCATED"}]')" = "$(printf '120\tALLOCATED\tABSENT\tMASTER_MISSING')"
test "$(run_shelf 20000000 20009999 '[]' | wc -l | tr -d ' ')" = 10000
if run_shelf 0 1 '[]' >/dev/null 2>&1; then echo "Nonpositive range accepted" >&2; exit 1; fi
if run_shelf 120 132 '[{"shelf_number":"9223372036854775808","state":"ALLOCATED"}]' >/dev/null 2>&1; then echo "Overflow evidence accepted" >&2; exit 1; fi
if run_shelf 120 132 '[{"shelf_number":120,"state":"ALLOCATED"}]' >/dev/null 2>&1; then echo "Untyped evidence accepted" >&2; exit 1; fi
test "$master_before" = "$("${psql[@]}" -qAtc 'SELECT md5(string_agg(row_to_json(a)::text, chr(10) ORDER BY id)) FROM app.mr_archive a')"
echo "PASS: 13 shelf classifications, range limits, conflicting registration, high number boundary, malformed evidence (PostgreSQL 16)"

# Registry migration and evidence-to-census integration, isolated synthetic DB only.
"${psql[@]}" -q -f "$root/backend-repo/src/main/resources/db/migration/V20261209190000__shelf_registration_evidence.sql"
"${psql[@]}" -q -f "$root/mrr-db/diagnostics/tests/shelf-registry-test.sql"
"${psql[@]}" -q -c 'GRANT SELECT ON app.v_mrr_shelf_registration_current TO census_reader'
registered="$("${psql[@]}" -U census_reader -qAtc "SELECT coalesce(jsonb_agg(jsonb_build_object('shelf_number', shelf_number::text, 'state', state)), '[]'::jsonb) FROM app.v_mrr_shelf_registration_current WHERE shelf_number BETWEEN 120 AND 126")"
test "$(run_shelf 120 121 "$registered")" = "$(printf '120\tUNKNOWN\tABSENT\tGAP_UNVERIFIED\n121\tALLOCATED\tABSENT\tMASTER_MISSING')"
test "$(run_shelf 126 126 "$registered")" = "$(printf '126\tCONFLICT\tABSENT\tALLOCATION_CONFLICT')"
if "${psql[@]}" -U census_reader -qc "INSERT INTO app.mrr_shelf_registration_event (shelf_number,source_key,revision,state,evidence_ref,actor_id) VALUES (122,'ledger',1,'VACANT','fixture',1)" >/dev/null 2>&1; then
  echo "Read-only role may register evidence" >&2; exit 1
fi
echo "PASS: registration history, revocation, predecessor checks, append-only protection, read-only rejection, census integration (PostgreSQL 16)"

# Competing revisions: exactly one append can succeed, regardless of scheduling.
append="INSERT INTO app.mrr_shelf_registration_event (shelf_number,source_key,revision,state,previous_state,evidence_ref,actor_id) VALUES (126,'allocation-ledger',2,'REVOKED','ALLOCATED','competing',1)"
("${psql[@]}" -q -c "$append" >"$work/race-a.log" 2>&1 && echo ok >"$work/race-a.status" || echo rejected >"$work/race-a.status") &
a=$!
("${psql[@]}" -q -c "$append" >"$work/race-b.log" 2>&1 && echo ok >"$work/race-b.status" || echo rejected >"$work/race-b.status") &
b=$!
wait "$a"; wait "$b"
test "$(cat "$work"/race-*.status | sort)" = "$(printf 'ok\nrejected')"
grep -q 'duplicate key' "$work"/race-*.log
test "$("${psql[@]}" -qAtc "SELECT count(*) FROM app.mrr_shelf_registration_event WHERE shelf_number=126 AND source_key='allocation-ledger' AND revision=2")" = 1
test "$("${psql[@]}" -qAtc "SELECT state FROM app.v_mrr_shelf_registration_current WHERE shelf_number=126")" = VACANT
echo "PASS: competing revision append, exactly one winner, conflict resolved only by explicit revocation"

# Compare the report with actual NULL restoration in the disposable cluster.
migrations="$root/backend-repo/src/main/resources/db/migration"
sed -n '/^CREATE OR REPLACE FUNCTION app.normalize_medical_record_code(/,/^\$\$;/p' "$migrations"/V20260716163000__*.sql | "${psql[@]}" -q
sed -n '/^CREATE OR REPLACE FUNCTION app.resolve_archive_id(/,/^\$\$;/p' "$migrations"/V20260715232620__*.sql | "${psql[@]}" -q
"${psql[@]}" -q -f "$migrations"/V20261018100000__*.sql
"${psql[@]}" -q <<'SQL'
INSERT INTO app.mr_archive(id,bah,sjh) VALUES (90001,'6543123',NULL),(90002,'10432123','6543124'),(90003,'10432124','987');
INSERT INTO app.mr_scan(id,bah,sjh,archive_id,uploadflag) VALUES
 (90001,'6543123',NULL,NULL,1),(90002,'06543123',NULL,NULL,1),
 (90003,'10432123','6543124',NULL,1),(90004,'6543123',NULL,NULL,0),
 (90005,'6543123',NULL,90001,1),(90006,'10432124','987',NULL,1);
CREATE TRIGGER scan_restore BEFORE UPDATE OF archive_id ON app.mr_scan
FOR EACH ROW EXECUTE FUNCTION app.resolve_scan_archive_reference();
SQL
risk() {
  "${psql[@]}" -U census_reader -qAt -v after_id="$1" -v upper_id="$2" -v batch_size="$3" \
    -f "$root/mrr-db/diagnostics/scan-compensation-risk.sql"
}
risk 90000 90005 5 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d==dict(lastId=90005,scannedCount=5,uniqueUnlinked=3,identityReview=0,explicitShelf=1,autoRelink=1,manualReview=1),d'
risk 90000 90005 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["lastId"]==90001 and d["autoRelink"]==1,d'
risk 90001 90002 5 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["lastId"]==90002 and d["manualReview"]==1,d'
risk 90005 90006 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["identityReview"]==1 and d["explicitShelf"]==0,d'
risk 90005 90005 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["scannedCount"]==0 and d["lastId"]==90005,d'
if risk 90000 90005 1001 >/dev/null 2>&1 || risk 90005 90000 1 >/dev/null 2>&1; then exit 1; fi
"${psql[@]}" -q <<'SQL'
BEGIN;
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM app.mr_scan WHERE id BETWEEN 90001 AND 90003 AND archive_id IS NOT NULL)
    THEN RAISE EXCEPTION 'unexpected diagnostic side effect'; END IF;
  UPDATE app.mr_scan SET archive_id=90001 WHERE id IN (90001,90002);
  UPDATE app.mr_scan SET archive_id=90002 WHERE id=90003;
  UPDATE app.mr_scan SET archive_id=NULL WHERE id BETWEEN 90001 AND 90003;
  IF (SELECT array_agg(archive_id ORDER BY id) FROM app.mr_scan WHERE id BETWEEN 90001 AND 90003)
       IS DISTINCT FROM ARRAY[90001,NULL,90002]::bigint[]
    THEN RAISE EXCEPTION 'trigger behavior changed'; END IF;
END $$;
ROLLBACK;
SQL
test "$("${psql[@]}" -qAtc 'SELECT count(*) FROM app.mr_scan WHERE id BETWEEN 90001 AND 90003 AND archive_id IS NULL')" = 3
echo "PASS: scan compensation risk vs real trigger, read-only pagination and rollback"

# Minimal shelf FK target; all scan, repair, review and event tables use the published migrations.
"${psql[@]}" -q -c 'CREATE TABLE app.mrr_shelf_census_observation(job_id bigint,shelf_number bigint,PRIMARY KEY(job_id,shelf_number))'
for version in 20261125101000 20261125104000 20261125111000 20261210040000 20261210050000; do
  "${psql[@]}" -q -f "$migrations"/V"$version"__*.sql
done
"${psql[@]}" -q <<'SQL'
INSERT INTO app.mrr_scan_census_job(upper_id,after_id,rule_version,status,requested_by,updated_by,processed,anomaly_count)
VALUES (90010,90010,1,'COMPLETED',1,1,6,6),(90010,0,1,'PAUSED',1,1,0,0);
INSERT INTO app.mrr_scan_census_issue(job_id,scan_id,link_state,candidate_state,observed_at)
SELECT 1,id,'UNLINKED','UNIQUE_CANDIDATE',now() FROM (VALUES(90001),(90002),(90003),(90005),(90010)) x(id);
INSERT INTO app.mrr_scan_census_issue(job_id,scan_id,link_state,candidate_state,observed_at)
VALUES (1,90004,'ORPHAN','UNIQUE_CANDIDATE',now());
INSERT INTO app.mrr_census_review_event(job_id,scan_id,revision,status,actor_id)
SELECT 1,scan_id,1,'CONFIRMED',1 FROM app.mrr_scan_census_issue;
INSERT INTO app.mrr_data_quality_repair_order(id,scan_id,entity_id,target_archive_id,source_fingerprint,target_fingerprint,
    status,proposed_by,approved_by,approved_at,applied_revision,census_job_id,census_review_event_id)
SELECT x.oid,x.sid,x.sid,90001,'test','test',x.state,1,2,now(),'test',1,e.id
FROM (VALUES (11,90001,'CANCELLED'),(12,90001,'COMPENSATED'),(13,90002,'APPLIED'),
             (14,90005,'VERIFIED'),(15,90010,'APPROVED')) x(oid,sid,state)
JOIN app.mrr_census_review_event e ON e.scan_id=x.sid;
INSERT INTO app.mrr_data_quality_repair_event(id,order_id,actor_id,action,before_archive_id,after_archive_id)
VALUES (31,12,2,'COMPENSATED',90001,NULL),(32,13,2,'APPLIED',NULL,90001),(33,14,3,'VERIFIED',90001,90001);
GRANT SELECT ON app.mrr_scan_census_job,app.mrr_scan_census_issue,app.mrr_data_quality_repair_order,
    app.mrr_data_quality_repair_event TO census_reader;
SQL
reconcile() {
  "${psql[@]}" -U census_reader -qAt -v job_id="$1" -v after_id="$2" -v batch_size="$3" \
    -f "$root/mrr-db/diagnostics/scan-repair-reconciliation.sql"
}
reconcile 1 -2147483649 2 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["lastId"]==90002 and d["issues"]==2 and d["states"]=={"COMPENSATED":1,"APPLIED":1} and d["linkMismatch"]==1 and d["eventMismatch"]==0,d'
reconcile 1 90002 4 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["lastId"]==90010 and d["issues"]==4 and d["unlinkedAtCensus"]==3 and d["states"]=={"NO_ORDER":1,"VERIFIED":1,"APPROVED":1} and d["missingScan"]==1 and d["eventMismatch"]==1 and d["linkMismatch"]==0,d'
reconcile 1 90003 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["issues"]==1 and d["lastId"]==90004 and d["states"]=={},d'
reconcile 1 90010 3 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["issues"]==0 and d["lastId"]==90010 and d["states"]=={},d'
if reconcile 2 0 1 >/dev/null 2>&1 || reconcile 1 0 1001 >/dev/null 2>&1 || reconcile 9 0 1 >/dev/null 2>&1; then exit 1; fi
echo "PASS: repair reconciliation, latest order, resume, missing source, FK and event drift"

# Resume across a page containing only an orphan. Never commit a failed page.
runner="$root/mrr-db/diagnostics/scan_repair_reconciliation.py"
resume_check() {
  PGHOST="$work" PGPORT=55439 PGUSER=census_reader PGDATABASE=postgres PATH="$pgbin:$PATH" \
    python3 "$runner" --checkpoint "$work/check.json" --batch-size 1 --job-id 1 --snapshot synthetic-A "$@"
}
"${psql[@]}" -q -c 'UPDATE app.mr_scan SET archive_id=90002 WHERE id=90003'
resume_check --max-pages 4 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["issues"]==4 and d["lastId"]==90004 and not d["complete"] and d["linkedWithoutOrder"]==1,d'
cp "$work/check.json" "$work/saved"
python3 - "$work/check.json" "$work/damaged.json" <<'PY'
import json,sys
data=json.load(open(sys.argv[1]))
data["lastId"]=90005
with open(sys.argv[2],"w") as f:
    json.dump(data,f)
PY
if resume_check --resume --checkpoint "$work/damaged.json" >/dev/null 2>&1; then exit 1; fi
# Hold the same OS lock as a concurrent process. No sleeps or timing assumptions.
PGHOST="$work" PGPORT=55439 PGUSER=census_reader PGDATABASE=postgres PATH="$pgbin:$PATH" \
  python3 - "$runner" "$work/check.json" <<'PY'
import fcntl,subprocess,sys
with open(sys.argv[2]+".lock","a+b") as lock:
    fcntl.flock(lock,fcntl.LOCK_EX)
    run=subprocess.run([sys.executable,sys.argv[1],"--checkpoint",sys.argv[2],"--resume",
                        "--job-id","1","--snapshot","synthetic-A"],capture_output=True,timeout=15)
    assert run.returncode==1 and "占用" in run.stderr.decode(),run
PY
cmp "$work/check.json" "$work/saved"
"${psql[@]}" -q -c 'REVOKE SELECT ON app.mrr_data_quality_repair_event FROM census_reader'
if resume_check --resume >/dev/null 2>&1; then exit 1; fi
cmp "$work/check.json" "$work/saved"
"${psql[@]}" -q -c 'GRANT SELECT ON app.mrr_data_quality_repair_event TO census_reader'
if resume_check >/dev/null 2>&1 || resume_check --resume --snapshot synthetic-B >/dev/null 2>&1 || resume_check --resume --job-id 2 >/dev/null 2>&1; then exit 1; fi
"${psql[@]}" -q -c 'UPDATE app.mrr_scan_census_job SET revision=1 WHERE id=1'
if resume_check --resume >/dev/null 2>&1; then exit 1; fi
cmp "$work/check.json" "$work/saved"
"${psql[@]}" -q -c 'UPDATE app.mrr_scan_census_job SET revision=0 WHERE id=1'
resume_check --resume --max-pages 2 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["issues"]==6 and not d["complete"],d'
resume_check --resume | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["complete"] and d["issues"]==6 and d["unlinkedAtCensus"]==5 and d["missingScan"]==1 and d["linkMismatch"]==1 and d["eventMismatch"]==1 and d["historyMismatch"]==4 and d["states"]["NO_ORDER"]==1,d'
resume_check --checkpoint "$work/once.json" --batch-size 10 --max-pages 2 >"$work/once.out"
cmp "$work/check.json" "$work/once.json"
"${psql[@]}" -q -c 'UPDATE app.mrr_scan_census_job SET processed=7,anomaly_count=7 WHERE id=1'
if resume_check --checkpoint "$work/short.json" --batch-size 10 --max-pages 2 >/dev/null 2>&1; then exit 1; fi
python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); assert not d["complete"] and d["issues"]==6,d' "$work/short.json"
"${psql[@]}" -q -c 'UPDATE app.mrr_scan_census_job SET processed=6,anomaly_count=6 WHERE id=1'
"${psql[@]}" -q <<'SQL'
INSERT INTO app.mrr_scan_census_job(upper_id,after_id,rule_version,status,requested_by,updated_by)
VALUES (-2147483649,-2147483649,1,'COMPLETED',1,1);
SQL
resume_check --job-id 3 --checkpoint "$work/empty.json" | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["complete"] and d["issues"]==0 and d["lastId"]==-2147483649 and not d["states"],d'
if resume_check --resume >/dev/null 2>&1; then exit 1; fi
echo "PASS: repair checkpoint, snapshot, revision, incomplete census, resumed totals and links without orders"

# A plausible last event alone must not hide a missing approval or wrong actor.
reconcile 1 90000 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["eventMismatch"]==0 and d["historyMismatch"]==1,d'
"${psql[@]}" -q <<'SQL'
-- Reconstruct a complete synthetic sequence using earlier event IDs.
INSERT INTO app.mrr_data_quality_repair_event(id,order_id,actor_id,action,before_archive_id,after_archive_id)
VALUES (1,12,1,'PROPOSED',NULL,NULL),(2,12,2,'APPROVED',NULL,NULL),(3,12,2,'APPLIED',NULL,90001),
       (4,14,1,'PROPOSED',NULL,NULL),(5,14,2,'APPROVED',NULL,NULL),(6,14,2,'APPLIED',NULL,90001),
       (7,13,1,'PROPOSED',NULL,NULL),(8,13,3,'APPROVED',NULL,NULL);
SQL
reconcile 1 90000 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["historyMismatch"]==0,d'
reconcile 1 90001 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["historyMismatch"]==1 and d["eventMismatch"]==0,d'
reconcile 1 90004 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["historyMismatch"]==0,d'
"${psql[@]}" -q -c "UPDATE app.mrr_data_quality_repair_event SET after_archive_id=90002 WHERE id=6"
reconcile 1 90004 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["historyMismatch"]==1 and d["eventMismatch"]==0,d'
# Both compensation paths are valid. A duplicate final action is not.
"${psql[@]}" -q <<'SQL'
INSERT INTO app.mrr_data_quality_repair_event(id,order_id,actor_id,action,before_archive_id,after_archive_id)
VALUES (20,12,3,'VERIFIED',90001,90001);
SQL
reconcile 1 90000 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["historyMismatch"]==0,d'
"${psql[@]}" -q <<'SQL'
INSERT INTO app.mrr_data_quality_repair_event(id,order_id,actor_id,action,before_archive_id,after_archive_id)
VALUES (40,12,2,'COMPENSATED',90001,NULL);
SQL
reconcile 1 90000 1 | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["historyMismatch"]==1 and d["eventMismatch"]==0,d'
echo "PASS: repair event history, missing steps, actor mismatch and wrong target"

# M2 field summaries must count only links whose current target matches the resolved identity.
sed -n '/^CREATE OR REPLACE FUNCTION app.try_parse_date(/,/^\$\$;/p' "$migrations"/V20260715232228__*.sql | "${psql[@]}" -q
"${psql[@]}" -q <<'SQL'
ALTER TABLE app.mr_statistics ADD COLUMN id integer GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    ADD COLUMN patientid text, ADD COLUMN patientname text, ADD COLUMN inpatientdepartment text,
    ADD COLUMN cid text, ADD COLUMN openerno text, ADD COLUMN type text, ADD COLUMN date text,
    ADD COLUMN dischargedate text, ADD COLUMN pages integer;
ALTER TABLE app.mr_archive_box_record ADD COLUMN id bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY;
ALTER TABLE app.mr_archive ADD COLUMN patient_id text, ADD COLUMN patient_name text,
    ADD COLUMN inpatient_department text, ADD COLUMN device_id text, ADD COLUMN operator_no text,
    ADD COLUMN archive_type text, ADD COLUMN archive_date date, ADD COLUMN discharge_date date, ADD COLUMN page_count integer;
UPDATE app.mr_archive SET patient_name='synthetic-master',page_count=12,device_id='synthetic-device' WHERE id=90001;
INSERT INTO app.mr_statistics(id,bah,archive_id,patientid,patientname,pages,date) VALUES
 (801,'6543123',90001,'synthetic-id','synthetic-source',12,'invalid'),
 (804,'6543123',NULL,NULL,'ignore-unlinked',9,NULL),
 (805,'6543123',90002,NULL,'ignore-foreign',8,NULL);
SQL
"${psql[@]}" -q -f "$migrations"/V20261210070000__*.sql
source_summary() {
  "${psql[@]}" -U census_reader -qAt -v summary=1 -v kind=STATISTICS -v after_id="$1" -v upper_id="$2" -v batch_size="$3" \
    -f "$root/mrr-db/diagnostics/archive-source-reconciliation.sql"
}
source_summary 800 805 2 | python3 -c '
import sys,json
raw=sys.stdin.read()
d=json.loads(raw)
assert "synthetic-" not in raw and "ignore-" not in raw
assert d["lastId"]=="804" and d["rows"]==2 and d["compared"]==1,d
assert d["links"]=={"LINKED_MATCH":1,"UNLINKED":1},d
f=d["fields"]
assert len(f)==9 and all(sum(c.values())==1 for c in f.values()),f
for field,state in [("patient_name","DIFFERENT"),("page_count","MATCH"),("patient_id","MASTER_EMPTY"),
                    ("device_id","SOURCE_EMPTY"),("archive_date","INVALID_SOURCE"),("operator_no","BOTH_EMPTY")]:
    assert f[field]=={state:1},f'
source_summary 804 805 2 | python3 -c 'import sys,json; d=json.load(sys.stdin); assert d["links"]=={"LINKED_WRONG_TARGET":1} and d["fields"]=={} and d["lastId"]=="805",d'
source_summary 805 805 1 | python3 -c 'import sys,json; d=json.load(sys.stdin); assert d==dict(lastId="805",rows=0,compared=0,links={},fields={}),d'
if source_summary 800 805 1001 >/dev/null 2>&1 || source_summary 805 800 1 >/dev/null 2>&1; then exit 1; fi
"${psql[@]}" -U census_reader -qAt -v kind=BOX -v summary=1 -v after_id=0 -v upper_id=1 -v batch_size=1 \
    -f "$root/mrr-db/diagnostics/archive-source-reconciliation.sql" | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["rows"]==1 and d["compared"]==0 and d["fields"]=={},d'
test "$("${psql[@]}" -U census_reader -qAt -v kind=STATISTICS -v after_id=800 -v upper_id=805 -v batch_size=2 \
    -f "$root/mrr-db/diagnostics/archive-source-reconciliation.sql" | cut -d'|' -f1)" = "$(printf '801\n804')"
echo "PASS: bounded nine-field summary, cursor, nulls, invalid date, excluded links and no raw payload"
