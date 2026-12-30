#!/usr/bin/env bash
# Synthetic PostgreSQL 16 database with a private socket. No connection to existing data.
set -euo pipefail
umask 077
root="$(cd "$(dirname "$0")/../../.." && pwd)"
: "${PGBIN:?Set PGBIN to the PostgreSQL 16 bin directory}"
export PATH="$PGBIN:$PATH"
[[ "$(postgres --version)" == *" 16."* ]]
source "$(dirname "$0")/local-tmp.sh"
work="$(mktemp -d "${TMPDIR:-/tmp}/mrr-consistency.XXXXXXXX")"
cleanup() {
  if [[ -f "$work/data/postmaster.pid" ]]; then
    pg_ctl -D "$work/data" -m immediate -w stop >/dev/null || return
  fi
  rm -rf "$work"
}
trap cleanup EXIT
unset PGSERVICE PGHOSTADDR PGOPTIONS PGUSER
export PGHOST="$work" PGPORT=55441 PGDATABASE=postgres
initdb -D "$work/data" -A trust --no-locale >/dev/null
pg_ctl -D "$work/data" -l "$work/postgres.log" -o "-h '' -k $work -p $PGPORT" -w start >/dev/null
admin() { psql -Xwq -v ON_ERROR_STOP=1 "$@"; }
admin <<'SQL'
CREATE SCHEMA app;
CREATE TABLE app.mr_archive (id bigint PRIMARY KEY, bah text, sjh text);
CREATE TABLE app.mr_scan (id integer PRIMARY KEY, bah text, sjh text, archive_id bigint, uploadflag integer);
CREATE TABLE app.mr_statistics (id integer PRIMARY KEY, bah text, sjh text, archive_id bigint);
CREATE TABLE app.mr_patient (bah text, sjh text, archive_id bigint);
CREATE TABLE app.mr_archive_box_record (id bigint PRIMARY KEY, bah text, sjh text, archive_id bigint);
CREATE ROLE consistency_reader LOGIN;
GRANT USAGE ON SCHEMA app TO consistency_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA app TO consistency_reader;
ALTER ROLE consistency_reader SET default_transaction_read_only=on;
SQL
migration="$root/backend-repo/src/main/resources/db/migration"
admin -f "$migration/V20260721122000__add_medical_record_code_match_key.sql"
admin -f "$migration/V20261210060000__archive_identity_resolver.sql"
report="$root/mrr-db/diagnostics/archive_consistency.py"
run() { PGUSER=consistency_reader python3 -B "$report" --checkpoint "$work/$1.json" --snapshot "$2" "${@:3}"; }
refuse() {
  if "$@" > "$work/rejected" 2>&1; then echo 'unexpected acceptance' >&2; exit 1; fi
}
run empty frozen > "$work/empty"
admin <<'SQL'
INSERT INTO app.mr_archive VALUES
 (1,'123',NULL),(2,'10000000','10100001'),(3,'10000000','10100002'),
 (4,'41','41'),(5,'0041',NULL),(6,'53','54');
INSERT INTO app.mr_scan VALUES
 (-1,'00000123','123',1,1), (0,'10000000','10100001',3,2),
 (1,'10000000',NULL,2,NULL), (4,'123',NULL,NULL,0),
 (10,'53','54',6,1),(22,'41',NULL,4,0),(31,NULL,'10100001',2,1),
 (42,'NONPUBLIC_RAW',NULL,NULL,0),(2147483647,'123',NULL,999,1);
INSERT INTO app.mr_statistics VALUES
 (0,'10000000','10100001',2),(1,'10000000','10100001',2),
 (4,'10000000','10100003',2),(7,'41',NULL,NULL);
INSERT INTO app.mr_archive_box_record VALUES
 (-9223372036854775808,'123',NULL,1),(9007199254740993,'123',NULL,3),(9223372036854775807,'123','124',NULL);
SQL
run many frozen --batch-size 2 > "$work/first"
cp "$work/many.json" "$work/original"
refuse run many frozen
refuse run many other --resume
refuse run many frozen --resume --batch-size 1001
admin -c 'INSERT INTO app.mr_archive(id) VALUES (500)'
refuse run many frozen --resume
admin -c 'DELETE FROM app.mr_archive WHERE id=500'
admin -c 'REVOKE SELECT ON app.mr_scan FROM consistency_reader'
refuse run many frozen --resume
admin -c 'GRANT SELECT ON app.mr_scan TO consistency_reader'
admin -c 'ALTER TABLE app.mr_scan ENABLE ROW LEVEL SECURITY'
refuse run many frozen --resume
admin -c 'ALTER TABLE app.mr_scan DISABLE ROW LEVEL SECURITY'
cmp "$work/original" "$work/many.json"
sed 's/"rows": 2/"rows": 9/' "$work/original" > "$work/bad.json"
refuse run bad frozen --resume
run many frozen --batch-size 3 --max-pages 5 --resume > "$work/final"
refuse run many frozen --resume
run single frozen > "$work/single"
cmp "$work/final" "$work/single"
# Master 1 has an implicit shelf. Other claims may only carry its explicit padded SJH.
admin -c "DELETE FROM app.mr_scan WHERE archive_id=999; INSERT INTO app.mr_scan VALUES (2,'10000888','000123',2,1),(3,NULL,'00123',NULL,1)"
PGUSER=consistency_reader psql -XwqAt -v after_id=0 -v upper_id=1 -v batch_size=1 \
  -f "$root/mrr-db/diagnostics/archive-link-coverage.sql" >"$work/coverage"
python3 - "$work/coverage" <<'CHECK'
import json
import sys
from pathlib import Path
d = json.loads(Path(sys.argv[1]).read_text())
assert d["masters"] == 1 and d["foreignOwner"] == d["partial"] == 1, d
CHECK
pg_ctl -D "$work/data" -l "$work/postgres.log" -w restart -m fast >/dev/null
cp "$work/original" "$work/restarted.json"
refuse run restarted frozen --resume
cmp "$work/original" "$work/restarted.json"
python3 - "$work" <<'PY'
import json
import sys
from pathlib import Path

work = Path(sys.argv[1])
empty = json.loads((work/"empty").read_text())
assert empty["complete"] and all(r["rows"] == 0 for r in empty["sources"].values())
first = json.loads((work/"first").read_text())
assert not first["complete"] and first["sources"]["scan"]["lastId"] == "0"
assert first["sources"]["box"]["lastId"] == "9007199254740993"
for file in ("first", "final", "many.json", "rejected"):
    text = (work/file).read_text()
    assert all(code not in text for code in ("10100001", "NONPUBLIC_RAW", "00000123"))
report = json.loads((work/"final").read_text())
assert report["complete"] and report["ruleVersion"] == 1
scan, stat, box = (report["sources"][k] for k in ("scan", "statistics", "box"))
assert scan["rows"] == 9 and scan["links"] == dict(UNLINKED=2, ORPHAN=1, LINKED_MATCH=1,
    LINKED_WRONG_TARGET=1, LINKED_CODE_CONFLICT=1, LINKED_UNVERIFIED=3)
assert scan["reasons"]["AMBIGUOUS"] == scan["reasons"]["SHELF_ONLY_CANDIDATE"] == 1
assert scan["unlinkedReasons"]["UNIQUE_MATCH"] == scan["unlinkedReasons"]["INVALID_CODE"] == 1
assert [scan["activity"][k]["rows"] for k in ("active","inactive","unknown")] == [5,3,1]
assert scan["activity"]["unknown"]["links"]["LINKED_UNVERIFIED"] == 1
assert stat["rows"] == 4 and stat["links"]["LINKED_MATCH"] == 2
assert stat["links"]["LINKED_CODE_CONFLICT"] == 1 and stat["unlinkedReasons"]["AMBIGUOUS"] == 1
assert box["rows"] == 3 and box["links"]["LINKED_WRONG_TARGET"] == 1
assert box["unlinkedReasons"]["CODE_CONFLICT"] == 1
for source in (scan, stat, box, *scan["activity"].values()):
    assert source["rows"] == sum(source["links"].values()) == sum(source["reasons"].values())
    assert source["links"]["UNLINKED"] == sum(source["unlinkedReasons"].values())
print("PASS archive consistency: three sources, immutable-copy guards and bounded resume")
PY
