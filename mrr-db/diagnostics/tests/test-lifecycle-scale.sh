#!/usr/bin/env bash
# Disposable PG16 fixture. No external database, business records or credentials.
set -euo pipefail
bin="${PGBIN:?Set PGBIN to the PostgreSQL 16 bin directory}"
"$bin/postgres" --version | grep -q ' 16\.'
source "$(dirname "$0")/local-tmp.sh"
work="$(mktemp -d "${TMPDIR:-/tmp}/mrr-scale.XXXXXXXX")"
sock="$(mktemp -d "$mrr_socket_parent/mrr-sock.XXXXXXXX")"
cleanup() {
  if [[ -f "$work/data/postmaster.pid" ]]; then
    "$bin/pg_ctl" -D "$work/data" -m fast -w stop || return 1
  fi
  rm -rf -- "$work" "$sock"
}
trap cleanup EXIT
unset PGSERVICE PGSERVICEFILE PGOPTIONS PGHOSTADDR
"$bin/initdb" -D "$work/data" --no-locale -E UTF8 --auth-local=trust --auth-host=reject >/dev/null
"$bin/pg_ctl" -D "$work/data" -l "$work/postgres.log" -w -o "-h '' -k $sock -p 55437" start
sql=("$bin/psql" -X -h "$sock" -p 55437 -d postgres -v ON_ERROR_STOP=1 -q)
"${sql[@]}" <<'SQL'
CREATE SCHEMA app;
SET search_path=app,pg_catalog;
SET statement_timeout='180s';
SET maintenance_work_mem='256MB';
CREATE UNLOGGED TABLE mr_archive(id bigint PRIMARY KEY);
INSERT INTO mr_archive SELECT generate_series(1,100000);
CREATE UNLOGGED TABLE mr_scan(id integer,archive_id bigint,pages integer,uploadflag integer,
                              btype integer,migration_status text);
CREATE UNLOGGED TABLE mr_statistics(id integer PRIMARY KEY,archive_id bigint);
CREATE UNLOGGED TABLE mr_archive_box_record(id integer PRIMARY KEY,archive_id bigint);
INSERT INTO mr_statistics SELECT id,id FROM mr_archive;
INSERT INTO mr_archive_box_record SELECT id,id FROM mr_archive;
-- Separate autocommit statements. No single 30M insert or mutation transaction.
SELECT format('INSERT INTO mr_scan SELECT i, CASE WHEN i%%100003=0 THEN NULL ELSE (i-1)%%100000+1 END,
    CASE WHEN i%%101=0 THEN NULL ELSE (i-1)/200000 END, CASE WHEN i%%13=0 THEN 0 ELSE 1 END,1,''pending''
    FROM generate_series(%s,%s) AS i',lo,lo+99999)
FROM generate_series(1,30000000,100000) AS lo
\gexec
\echo loaded
ALTER TABLE mr_scan ADD PRIMARY KEY(id);
CREATE INDEX idx_mr_scan_archive_pages ON mr_scan(archive_id,pages,id) WHERE archive_id IS NOT NULL;
ANALYZE mr_archive;
ANALYZE mr_scan;
ALTER TABLE mr_scan ADD CONSTRAINT fk_mr_scan_archive FOREIGN KEY(archive_id) REFERENCES mr_archive(id) ON DELETE SET NULL NOT VALID;
ALTER TABLE mr_statistics ADD CONSTRAINT fk_mr_statistics_archive FOREIGN KEY(archive_id) REFERENCES mr_archive(id) ON DELETE SET NULL NOT VALID;
ALTER TABLE mr_archive_box_record ADD CONSTRAINT fk_archive_box_record_archive FOREIGN KEY(archive_id) REFERENCES mr_archive(id) ON DELETE SET NULL NOT VALID;
CREATE TABLE checkpoint(last_id int PRIMARY KEY, seen bigint, missing bigint, orphan bigint);
INSERT INTO checkpoint VALUES(0,0,0,0);
-- A page commits its checkpoint atomically. Resume using the last committed key.
CREATE PROCEDURE advance() LANGUAGE plpgsql AS $$
DECLARE prev checkpoint;
BEGIN
  SELECT * INTO STRICT prev FROM checkpoint ORDER BY last_id DESC LIMIT 1;
  INSERT INTO checkpoint
  SELECT max(s.id),prev.seen+count(*),prev.missing+count(*) FILTER(WHERE s.archive_id IS NULL),
    prev.orphan+count(*) FILTER(WHERE s.archive_id IS NOT NULL AND a.id IS NULL)
  FROM mr_scan s LEFT JOIN mr_archive a ON a.id=s.archive_id
  WHERE s.id>prev.last_id AND s.id<=prev.last_id+100000;
END $$;
SELECT 'CALL advance()' FROM generate_series(1,150)
\gexec
BEGIN;
CALL advance();
ROLLBACK;
SELECT 1/(max(last_id)=15000000)::int FROM checkpoint;
SQL
# Open a new connection after the interrupted page.
"${sql[@]}" <<'SQL'
SET search_path=app,pg_catalog;
SET statement_timeout='180s';
SELECT 'CALL advance()' FROM generate_series(1,150)
\gexec
SELECT * FROM checkpoint ORDER BY last_id DESC LIMIT 1;
SELECT 1/(last_id=30000000 AND seen=30000000 AND missing=299 AND orphan=0)::int FROM checkpoint ORDER BY last_id DESC LIMIT 1;
BEGIN;
ALTER TABLE mr_scan VALIDATE CONSTRAINT fk_mr_scan_archive;
ALTER TABLE mr_statistics VALIDATE CONSTRAINT fk_mr_statistics_archive;
ALTER TABLE mr_archive_box_record VALIDATE CONSTRAINT fk_archive_box_record_archive;
SELECT 1/(count(*)=3)::int FROM pg_constraint WHERE connamespace='app'::regnamespace AND contype='f' AND convalidated;
ROLLBACK;
SELECT 1/(count(*)=3)::int FROM pg_constraint WHERE connamespace='app'::regnamespace AND contype='f' AND NOT convalidated;
DO $$
DECLARE plan json;
BEGIN
  EXECUTE 'EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) SELECT id,archive_id,pages,btype,uploadflag,migration_status
    FROM mr_scan WHERE archive_id=41 AND uploadflag<>0 AND pages IS NOT NULL AND (pages,id)>(30,6000041)
    ORDER BY pages,id LIMIT 51' INTO plan;
  IF plan::text NOT LIKE '%idx_mr_scan_archive_pages%' OR plan::text LIKE '%Seq Scan%'
      OR (plan->0->'Plan'->>'Actual Rows')::int <> 51 THEN RAISE EXCEPTION 'unexpected cursor plan %',plan; END IF;
  RAISE NOTICE 'cursor index=idx_mr_scan_archive_pages rows=51 ms=% hits=% reads=%',
    plan->0->>'Execution Time',plan->0->'Plan'->>'Shared Hit Blocks',plan->0->'Plan'->>'Shared Read Blocks';
END $$;
\echo PASS scale, resume, foreign-key rehearsal and cursor plan
SQL
