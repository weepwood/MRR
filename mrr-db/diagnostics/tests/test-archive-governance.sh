#!/usr/bin/env bash
# Test only. A new Unix socket and database are mandatory. No external database parameter.
set -euo pipefail
umask 077
root="$(cd "$(dirname "$0")/../../.." && pwd)"
: "${PGBIN:?Set PGBIN to the PostgreSQL 16 bin directory}"
export PATH="$PGBIN:$PATH"
[[ "$(postgres --version)" == *" 16."* ]]
source "$(dirname "$0")/local-tmp.sh"
work="$(mktemp -d "${TMPDIR:-/tmp}/mrr-gov.XXXXXXXX")"
cleanup() {
  if [[ -f "$work/data/postmaster.pid" ]]; then
    pg_ctl -D "$work/data" -m fast -w stop >/dev/null || return
  fi
  [[ "$work" = */mrr-gov.???????? ]] && rm -rf "$work"
}
trap cleanup EXIT
initdb -D "$work/data" -U fixture --no-locale --encoding=UTF8 --auth-host=reject --auth-local=trust >"$work/init.log"
pg_ctl -D "$work/data" -l "$work/postgres.log" -o "-h '' -k $work -p 55418" -w start >/dev/null
sql() {
  env -i PATH="$PATH" HOME="$work" PGOPTIONS="-c search_path=app,public" \
    psql -Xwq -h "$work" -p 55418 -U "$1" -d postgres -v ON_ERROR_STOP=1 "${@:2}"
}
dir="$root/mrr-db/diagnostics/governance"
sql fixture -c 'CREATE SCHEMA app'
guard="$root/backend-repo/src/main/resources/db/migration/V20261231020000__archive_write_conflict_guard.sql"
test -f "$guard"
migrate() {
  local file="$1"
  if [[ -f "$file.conf" ]] || grep -qi 'create.*index concurrently' "$file"; then
    sql fixture -f "$file" >/dev/null
  else
    sql fixture -1 -f "$file" >/dev/null
  fi
}
for file in "$root"/backend-repo/src/main/resources/db/migration/V*.sql; do
  [[ "$file" != "$guard" ]] || break
  migrate "$file"
done
sql fixture <<'SQL'
CREATE ROLE audit_fixture LOGIN;
GRANT USAGE ON SCHEMA app TO audit_fixture;
GRANT SELECT ON ALL TABLES IN SCHEMA app TO audit_fixture;
ALTER ROLE audit_fixture SET default_transaction_read_only=on;
SQL
# Exercise the documented psql export path against this disposable socket only.
cat > "$work/service.conf" <<CONFIG
[mrr_review_copy]
host=$work
port=55418
user=audit_fixture
dbname=postgres
CONFIG
for name in 01-readiness 02-summary; do
  env -i PATH="$PATH" HOME="$work" PGSERVICEFILE="$work/service.conf" \
    psql -X -q -w -v ON_ERROR_STOP=1 --csv -d "service=mrr_review_copy" -f "$dir/$name.sql" -o "$work/$name.csv"
done
mv "$work/01-readiness.csv" "$work/check.csv"
if grep -q STOP "$work/check.csv"; then cat "$work/check.csv"; exit 1; fi
grep -q 'fk.mr_scan,REVIEW_HISTORY' "$work/check.csv"
grep -q 'patient_unique_archive_id,OK' "$work/check.csv"
grep -q 'trigger.trg_mr_statistics_sync_archive,OK' "$work/check.csv"
grep -Fqx 'trigger.trg_mrr_archive_guard_insert,REVIEW_TRIGGERS' "$work/check.csv"
mv "$work/02-summary.csv" "$work/empty.csv"
# Characterize legacy direct writes with the real triggers. This is evidence of risk, not approval.
sql fixture <<'SQL'
INSERT INTO app.mr_archive(bah,sjh) VALUES
 ('16100001','710121'), ('16100002','710122'), ('16100004','710123');
INSERT INTO app.mr_scan(bah,sjh,uploadflag,filename) VALUES ('16100001','00710121',1,'legacy.jpg');
INSERT INTO app.mr_statistics(bah,sjh) VALUES ('16100003','710122');
INSERT INTO app.mr_scan(bah,sjh,uploadflag,filename,archive_id)
SELECT '16100004','710124',1,'review.jpg',id FROM app.mr_archive WHERE sjh='710123';
DO $$
BEGIN
    IF (SELECT count(*) FROM app.mr_archive WHERE app.numeric_code_key(sjh)='710121') <> 2
       OR (SELECT resolution_state FROM app.resolve_archive_identity_v1('16100001','710121'))
            IS DISTINCT FROM 'AMBIGUOUS'
       OR (SELECT bah FROM app.mr_archive WHERE sjh='710122') IS DISTINCT FROM '16100003' THEN
        RAISE EXCEPTION 'W01/W02 legacy behavior changed. Reassess the baseline and controls.';
    END IF;
END $$;
SQL
for name in 02-summary 03-review-page 05-priority; do
  sql audit_fixture --csv -f "$dir/$name.sql" > "$work/legacy-$name.csv"
done
python3 - "$work" <<'PY'
import csv, pathlib, sys
def report(name):
    with (pathlib.Path(sys.argv[1]) / f'legacy-{name}.csv').open(encoding='utf-8') as file:
        return list(csv.DictReader(file))
summary = report('02-summary')
assert any(r['source']=='统计' and r['link_state']=='LINKED_MATCH' and r['row_count']=='1' for r in summary)
assert any(r['source']=='扫描' and r['link_state']=='LINKED_CODE_CONFLICT'
           and r['finding']=='NO_MATCH' and r['row_count']=='1' for r in summary)
group, = [r for r in report('05-priority') if r['source']=='扫描' and r['link_state']=='LINKED_CODE_CONFLICT']
row, = [r for r in report('03-review-page') if r['kind']=='SCAN' and r['source_id']==group['example_source_id']]
assert group['affected_rows']=='1' and group['finding']==row['reason']=='NO_MATCH'
assert group['current_archive_id']==row['current_archive_id'] and row['current_archive_id']
assert row['link_state']=='LINKED_UNVERIFIED'
assert row['summary_link_state']==group['link_state']=='LINKED_CODE_CONFLICT'
assert row['summary_finding']==group['finding'] and row['summary_scope']==group['scope']
assert row['priority']=='HOLD' and '暂停' in row['next_step']
print('PASS original conflict retained alongside source review. W01/W02 still require site controls.')
PY
# Migrate the same dirty database. Future migrations must run too, in version order.
sql fixture -Atc 'select to_jsonb(a) from app.mr_archive a order by a.id' >"$work/before"
for file in "$root"/backend-repo/src/main/resources/db/migration/V*.sql; do
  if [[ "$file" < "$guard" ]]; then continue; fi
  migrate "$file"
done
sql fixture -Atc 'select to_jsonb(a) from app.mr_archive a order by a.id' >"$work/after"
cmp "$work/before" "$work/after"
sql audit_fixture --csv -f "$dir/01-readiness.sql" >"$work/upgraded.csv"
grep -q 'trigger.trg_mrr_archive_guard_insert,OK' "$work/upgraded.csv"
grep -q 'trigger.trg_mrr_archive_guard_update,OK' "$work/upgraded.csv"
for source in mr_scan mr_archive_box_record mr_statistics; do
  grep -Fqx "trigger.$source.zz_mrr_archive_link,OK" "$work/upgraded.csv"
done
sql fixture <<'SQL'
DO $$
DECLARE
    problem text;
    reason text;
BEGIN
    -- The conflicting W02 write below uses the original ID, now different from the overwritten value.
    FOREACH problem IN ARRAY ARRAY[
        $x$INSERT INTO app.mr_scan(bah,sjh,uploadflag) VALUES ('16100001','000710121',1)$x$,
        $x$INSERT INTO app.mr_statistics(bah,sjh) VALUES ('16100002','710122')$x$,
        $x$INSERT INTO app.mr_archive_box_record(bah,sjh,box_no) VALUES ('16100001','0710121','SYN')$x$
    ] LOOP
        BEGIN
            EXECUTE problem;
            RAISE EXCEPTION 'Legacy conflict was not rejected';
        EXCEPTION WHEN SQLSTATE '23M01' THEN
            GET STACKED DIAGNOSTICS reason = CONSTRAINT_NAME;
            IF reason IS DISTINCT FROM 'mrr_archive_write_conflict' THEN RAISE; END IF;
        END;
    END LOOP;
END $$;
SQL
sql fixture -Atc 'select to_jsonb(a) from app.mr_archive a order by a.id' >"$work/rejected"
cmp "$work/before" "$work/rejected"
sql audit_fixture --csv -f "$dir/02-summary.sql" >"$work/guarded-summary.csv"
cmp "$work/legacy-02-summary.csv" "$work/guarded-summary.csv"
# A disabled guard must not be mistaken for a working one. Disposable lab only.
sql fixture -c 'ALTER TABLE app.mr_scan DISABLE TRIGGER zz_mrr_archive_link'
sql audit_fixture --csv -f "$dir/01-readiness.sql" >"$work/missing-guard.csv"
grep -Fqx 'trigger.mr_scan.zz_mrr_archive_link,REVIEW_TRIGGERS' "$work/missing-guard.csv"
grep -Fqx 'trigger.mr_statistics.zz_mrr_archive_link,OK' "$work/missing-guard.csv"
sql fixture -c 'ALTER TABLE app.mr_scan ENABLE TRIGGER zz_mrr_archive_link'
echo 'PASS legacy upgrade preserves every master and rejects conflicting scan, box and statistics writes'
sql fixture -c 'TRUNCATE app.mr_scan, app.mr_statistics, app.mr_archive RESTART IDENTITY CASCADE'
# Only this private synthetic cluster has impossible historical states injected.
sql fixture <<'SQL'
BEGIN;
SET LOCAL session_replication_role=replica;
INSERT INTO app.mr_archive (id,bah,sjh) VALUES
 (1,'11000211','722211'), (2,'11000211','722212'), (3,'732211',null),
 (4,'12000213','722213'), (5,'13000213','00722213'), (6,'0','0');
INSERT INTO app.mr_patient (id,bah,sjh,archive_id,idcard) VALUES
 (1,'11000211','00722211',1,'private-A'),(2,'11000211','722212',null,'private-A'),
 (3,'00722211',null,null,'private-B'),(4,'11000211','722211',null,null),
 (5,'732211',null,2,'private-X'),(6,'12000213','722213',null,'private-Y');
INSERT INTO app.mr_statistics (id,bah,sjh,archive_id) VALUES
 (1,'11000211','722211',1),(2,'11000211','722212',2),(3,'11000211','722212',666),
 (4,'11000211',null,null),(5,'899991',null,null);
INSERT INTO app.mr_archive_box_record (bah,sjh,box_no,archive_id) VALUES
 ('11000211','722211','private-z',2),('11000211','722212','private-y',null);
INSERT INTO app.mr_scan (id,bah,sjh,archive_id,uploadflag,filename) VALUES
 (1,'11000211','722211',1,1,'private.jpg'),(2,'11000211','722211',1,1,'private.jpg'),
 (3,'11000211','722212',2,0,'private.jpg'),(4,'11000211','722212',null,1,'private.jpg'),
 (5,'11000211','722212',1,1,'private.jpg'),(6,null,'722211',null,1,'private.jpg');
COMMIT;
SQL
for file in "$dir"/*.sql; do
  sql audit_fixture --csv -f "$file" > "$work/$(basename "$file").csv"
done
# Mutate the statement in the private lab only. No partial ledger is usable after failure.
python3 - "$dir/02-summary.sql" "$work" <<'PY'
import sys
from pathlib import Path
sql, work = Path(sys.argv[1]).read_text(), Path(sys.argv[2])
omit = "select * from observed where activity<>'失效'"
extra = " union all (select * from observed where activity='有效' and n=1 limit 1)"
for name, query in [('omit',omit),('double','select * from observed'+extra),('shift',omit+extra)]:
    faulty = sql.replace("FROM observed GROUP BY", "FROM (" + query + ") faulty GROUP BY")
    assert faulty != sql
    (work / f'fault-{name}.sql').write_text(faulty)
resolver = "app.resolve_archive_identity_v1(pairs.bah,pairs.sjh)"
for name, suffix in [('missing',' where false'),('duplicate',' union all select * from '+resolver)]:
    faulty = sql.replace(resolver,"(select * from "+resolver+suffix+")")
    assert faulty != sql
    (work / f'fault-{name}.sql').write_text(faulty)
PY
for fault in "$work"/fault-*.sql; do
  sql audit_fixture --csv -f "$fault" > "$work/fault.csv"
  test "$(wc -l < "$work/fault.csv")" -eq 2
  grep -q '^核对,全部,STOP,INTEGRITY_FAILED,,核对失败' "$work/fault.csv"
  if python3 "$dir/compare.py" "$work/empty.csv" "$work/fault.csv" >/dev/null 2>&1; then exit 1; fi
done
echo 'PASS fail closed on omitted, duplicate, shifted totals and missing or duplicate pair resolutions'
sql fixture <<'SQL'
BEGIN;
SET LOCAL session_replication_role=replica;
INSERT INTO app.mr_scan (id,bah,sjh,archive_id,uploadflag,filename)
VALUES (7,'11000211','722212',1,1,'private.jpg');
COMMIT;
SQL
sql audit_fixture --csv -f "$dir/05-priority.sql" > "$work/combined.csv"
sed 's/0::bigint AS after_group, 100 AS page_size/1::bigint AS after_group, 1 AS page_size/' "$dir/05-priority.sql" | sql audit_fixture --csv > "$work/next.csv"
# A second group with both explicit/implicit claims and a missing document. Exercise status partitions.
sql fixture <<'SQL'
BEGIN;
SET LOCAL session_replication_role=replica;
INSERT INTO app.mr_patient (id,bah,sjh,idcard) VALUES
 (7,'00853311','853311','private-C'), (8,'853311',NULL,'private-D'), (9,'13001234','0853311',' ');
INSERT INTO app.mr_scan (id,bah,sjh,archive_id,uploadflag,filename) VALUES
 (9,'11000211','722212',1,NULL,'private.jpg'),(10,'11000211','722212',1,0,'private.jpg');
UPDATE app.mr_archive_box_record SET status='MISSING' WHERE archive_id IS NOT NULL;
COMMIT;
SQL
for file in 02-summary 03-review-page 04-conflict-groups 05-priority; do
  sql audit_fixture --csv -f "$dir/$file.sql" > "$work/extended-$file.csv"
done
sed 's/0::bigint AS after_group, 50 AS page_size/1::bigint AS after_group, 1 AS page_size/' "$dir/04-conflict-groups.sql" |
  sql audit_fixture --csv > "$work/conflicts-next.csv"
# Exact 05 -> 03 navigation must respect both source type and ID. ID 8 is absent between 7 and 9.
for id in 5 8; do
  sed "s/NULL::text AS focus_source, NULL::bigint AS focus_id/'扫描'::text AS focus_source, $id::bigint AS focus_id/" \
      "$dir/03-review-page.sql" | sql audit_fixture --csv > "$work/focus-$id.csv"
done
python3 - "$work" <<'PY'
import csv,sys
from collections import Counter
from pathlib import Path
def rows(name):
    text=(Path(sys.argv[1])/(name+'.csv')).read_text()
    assert not any(s in text for s in ['private','722211','11000211','853311'])
    return list(csv.DictReader(text.splitlines()))
summary=rows('extended-02-summary')
details=rows('extended-03-review-page')
groups=rows('extended-04-conflict-groups')
queue=rows('extended-05-priority')
assert len(details)==31 and len({(r['kind'],r['source_id']) for r in details})==31
def key(r, prefix=''):
    return tuple(r[prefix+name] for name in ('source','scope','link_state','finding'))
expected={key(r):int(r['row_count']) for r in summary if r['link_state'] not in ('TOTAL','CROSS_CHECK')}
assert Counter(key(r,'summary_') for r in details)==expected
high={'MASTER_REVIEW','ORPHAN','LINKED_WRONG_TARGET','LINKED_CODE_CONFLICT'}
actual=Counter()
for q in queue:
    actual[key(q)]+=int(q['affected_rows'])
    row,=[r for r in details if r['source_id']==q['example_source_id'] and r['summary_source']==q['source']]
    assert key(row,'summary_')==key(q) and row['current_archive_id']==q['current_archive_id']
    assert row['priority']==('MASTER_REVIEW' if q['link_state']=='MASTER_REVIEW' else 'HOLD')
assert actual=={k:v for k,v in expected.items() if k[2] in high}
assert {'有效','失效','状态未知','其他状态'} <= {q['scope'] for q in queue}
focus,=rows('focus-5')
assert focus['kind']=='SCAN' and focus['source_id']=='5' and focus['priority']=='HOLD'
assert not rows('focus-8')
assert [r['patient_source_id'] for r in groups]==['1','3','4','7','8','9']
assert [r['patient_source_id'] for r in groups if r['document_state']=='MISSING']==['4','9']
assert all(r['total_groups']=='2' and r['group_rows']=='3' for r in groups)
assert rows('conflicts-next')==groups[3:]
assert [r['row_count'] for r in summary if r['finding']=='PATIENT_SHELF_ID_CONFLICT']==['2']
print(f'PASS {len(details)} source rows, {len(queue)} priority groups, exact or absent example and 2 full document groups')
PY
# Snapshot of this private cluster. Compare by immutable archive ID, never by source codes.
env -i PATH="$PATH" HOME="$work" createdb -w -h "$work" -p 55418 -U fixture -T postgres before_copy
cat >> "$work/service.conf" <<CONFIG
[mrr_review_before]
host=$work
port=55418
user=audit_fixture
dbname=before_copy
CONFIG
compare_masters() {
  env -i PATH="$PATH" HOME="$work" PGSERVICEFILE="$work/service.conf" PYTHONDONTWRITEBYTECODE=1 \
    python3 "$dir/compare-masters.py" mrr_review_before mrr_review_copy "$@"
}
compare_masters > "$work/unchanged"
grep -q '原编号一致.*6' "$work/unchanged"
sql fixture <<'SQL'
-- Synthesize a second pre-upgrade snapshot for the read-only comparison.
BEGIN;
ALTER TABLE app.mr_archive DISABLE TRIGGER trg_mrr_archive_guard_update;
UPDATE app.mr_archive SET bah='19400586' WHERE id=1;
UPDATE app.mr_archive SET bah='011000211' WHERE id=2;
ALTER TABLE app.mr_archive ENABLE TRIGGER trg_mrr_archive_guard_update;
COMMIT;
DELETE FROM app.mr_archive WHERE id=6;
INSERT INTO app.mr_archive(id,bah,sjh) VALUES (25,'12345678','812300');
SQL
compare_masters > "$work/summary"
! grep -q '主档 ID 示例' "$work/summary" || exit 1
compare_masters --examples 2 > "$work/examples"
for label in '仅前次存在' '仅本次存在' '仅格式变化' '编号变化' '主档 ID 示例'; do
  grep -q "${label}.*1$" "$work/examples"
done
if grep -Eq '19400586|11000211|722211|private' "$work/examples"; then exit 1; fi
# A successful query through a policy-filtered view of the table must never count as a complete run.
sql fixture -c 'GRANT UPDATE (archive_id) ON app.mr_patient TO audit_fixture'
sql audit_fixture --csv -f "$dir/01-readiness.sql" > "$work/writable"
grep -q 'mr_patient,STOP' "$work/writable"
sql fixture -c 'REVOKE UPDATE (archive_id) ON app.mr_patient FROM audit_fixture; ALTER TABLE app.mr_patient ENABLE ROW LEVEL SECURITY'
sql audit_fixture --csv -f "$dir/01-readiness.sql" > "$work/partial"
grep -q 'mr_patient,STOP' "$work/partial"
if compare_masters > "$work/rejected" 2>/dev/null; then exit 1; fi
test ! -s "$work/rejected"
echo 'PASS master comparison, separate copies, format vs code changes and access denial'
if sql audit_fixture --csv -f "$dir/02-summary.sql" > "$work/filtered" 2>/dev/null; then exit 1; fi
test ! -s "$work/filtered"
sql fixture -c 'ALTER TABLE app.mr_patient DISABLE ROW LEVEL SECURITY; REVOKE SELECT ON app.mr_patient FROM audit_fixture'
sql audit_fixture --csv -f "$dir/01-readiness.sql" > "$work/permissions"
grep -q 'mr_patient,STOP' "$work/permissions"
if sql audit_fixture --csv -f "$dir/02-summary.sql" >"$work/refused" 2>/dev/null; then exit 1; fi
test ! -s "$work/refused"
python3 - "$work" <<'PY'
import csv,sys
from pathlib import Path
d=Path(sys.argv[1])
def rows(filename):
    text=(d/filename).read_text()
    assert 'private' not in text
    return list(csv.DictReader(text.splitlines()))
empty=rows('empty.csv')
assert len(empty)==10 and all(r['row_count']=='0' for r in empty)
data=rows('02-summary.sql.csv')
assert not any('722211' in str(r) or '11000211' in str(r) for r in data)
def count(source,link,finding=None,scope=None):
    return sum(int(r['row_count']) for r in data if r['source']==source and r['link_state']==link
               and (finding is None or finding==r['finding']) and (scope is None or scope==r['scope']))
for src,total in {'主档':6,'住院':6,'统计':5,'扫描':6,'装箱':2}.items():
    assert count(src,'TOTAL')==total
    assert sum(int(r['row_count']) for r in data if r['source']==src and r['link_state'] not in ('CROSS_CHECK','TOTAL'))==total
assert count('扫描','LINKED_MATCH',scope='有效')==2
assert count('扫描','LINKED_MATCH',scope='失效')==1
assert count('扫描','UNLINKED','SHELF_ONLY_CANDIDATE')==1
assert count('住院','UNLINKED','AMBIGUOUS')==1
assert count('住院','UNLINKED','UNIQUE_MATCH')==2
assert count('统计','ORPHAN')==1
assert count('统计','CROSS_CHECK','NO_ACTIVE_SCAN')==1
assert count('装箱','LINKED_WRONG_TARGET')==1
assert count('证件','CROSS_CHECK','PATIENT_SHELF_ID_CONFLICT')==1
review=rows('03-review-page.sql.csv')
assert len(review)==25
assert all('722211' not in str(r) and '11000211' not in str(r) for r in review)
assert [r['patient_source_id'] for r in rows('04-conflict-groups.sql.csv')]==['1','3','4']
queue=rows('05-priority.sql.csv')
assert queue and all(r['link_state'] in ('MASTER_REVIEW','ORPHAN','LINKED_WRONG_TARGET','LINKED_CODE_CONFLICT') for r in queue)
assert all('722211' not in str(r) and '11000211' not in str(r) for r in queue)
for src in ('主档','住院','统计','扫描','装箱'):
    for link in ('MASTER_REVIEW','ORPHAN','LINKED_WRONG_TARGET','LINKED_CODE_CONFLICT'):
        assert sum(int(r['affected_rows']) for r in queue if r['source']==src and r['link_state']==link)==count(src,link)
combined=rows('combined.csv')
assert combined[0]['source']=='扫描' and combined[0]['example_source_id']=='5'
assert combined[0]['affected_rows']=='2' and int(combined[0]['total_groups'])==len(combined)
assert rows('next.csv')==combined[1:2]
print('PASS isolated PostgreSQL 16, five reports, privacy, partial permissions, empty tables and 25 source rows')
PY

python3 "$dir/compare.py" "$work/empty.csv" "$work/02-summary.sql.csv" >"$work/diff"
grep -q '住院未关联.*+4' "$work/diff"
if python3 "$dir/compare.py" "$work/empty.csv" "$work/03-review-page.sql.csv" >/dev/null 2>&1; then exit 1; fi
sed '/,TOTAL,/d' "$work/02-summary.sql.csv" > "$work/truncated.csv"
if python3 "$dir/compare.py" "$work/empty.csv" "$work/truncated.csv" >/dev/null 2>&1; then exit 1; fi
echo 'PASS comparison and rejection of incomplete or detailed files'
