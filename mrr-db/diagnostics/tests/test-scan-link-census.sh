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
psql=("$pgbin/psql" -X -h "$work" -p 55439 -d postgres -v ON_ERROR_STOP=1)
"${psql[@]}" -q -f "$root/mrr-db/diagnostics/tests/scan-link-census-fixture.sql"
"${psql[@]}" -q -f "$root/backend-repo/src/main/resources/db/migration/V20260721122000__add_medical_record_code_match_key.sql"
"${psql[@]}" -q -c 'CREATE ROLE census_reader LOGIN; GRANT USAGE ON SCHEMA app TO census_reader; GRANT SELECT ON app.mr_archive, app.mr_scan TO census_reader;'
before="$("${psql[@]}" -qAtc 'SELECT md5(string_agg(row_to_json(s)::text, chr(10) ORDER BY id)) FROM app.mr_scan s')"
query="$root/mrr-db/diagnostics/scan-link-census.sql"
expected="$root/mrr-db/diagnostics/tests/scan-link-census-expected.tsv"
run_page() {
  "${psql[@]}" -U census_reader -qAt -F $'\t' -v after_id="$1" -v upper_id="$2" -v batch_size="$3" -f "$query"
}
{ run_page 0 20 5; run_page 5 20 5; run_page 10 20 5; run_page 15 20 5; } > "$work/actual.tsv"
diff -u "$expected" "$work/actual.tsv"
test -z "$(run_page 20 20 5)"
test "$(run_page 0 15 0 | wc -l | tr -d ' ')" = 1
if run_page "'; DELETE FROM app.mr_scan; --" 15 5 >/dev/null 2>&1; then
  echo "Invalid cursor accepted" >&2; exit 1
fi
test "$("${psql[@]}" -qAtc 'SELECT count(*) FROM app.mr_scan')" = 21
test "$before" = "$("${psql[@]}" -qAtc 'SELECT md5(string_agg(row_to_json(s)::text, chr(10) ORDER BY id)) FROM app.mr_scan s')"
"${psql[@]}" -q -c 'INSERT INTO app.mr_scan SELECT i, NULL, NULL, NULL, 0 FROM generate_series(101,10101) i'
test "$(run_page 100 10101 50000 | wc -l | tr -d ' ')" = 10000
test "$(run_page 10100 10101 50000 | wc -l | tr -d ' ')" = 1
echo "PASS: 20 classifications, cursor coverage, upper bound, empty page, bounded size, invalid input, unchanged source rows (PostgreSQL 16)"
