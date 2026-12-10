#!/usr/bin/env bash
# Starts an isolated PostgreSQL 16 instance; never uses an existing database.
set -euo pipefail
root="$(cd "$(dirname "$0")/../../.." && pwd)"
pgbin="${PGBIN:?Set PGBIN to the PostgreSQL 16 bin directory}"
case "$("$pgbin/postgres" --version)" in
  *" 16."*) ;;
  *) echo "PostgreSQL 16 required" >&2; exit 1;;
esac
work="$(mktemp -d /tmp/mrr-census.XXXXXXXX)"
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
