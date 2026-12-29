"""Disposable PostgreSQL 16 TLS backup, rotation and post-backup WAL replay."""
import argparse
import gzip
import os
import secrets
import shutil
import socket
import subprocess
import tarfile
import tempfile
import time
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("--bin", required=True, type=Path)
pg = parser.parse_args().bin.resolve(strict=True)
def run(*cmd, **kwargs):
    return subprocess.run(cmd, text=True, check=True, stdout=subprocess.PIPE, **kwargs).stdout.strip()
if " 16." not in run(pg / "postgres", "--version"):
    raise SystemExit("PG16 required")
def port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return str(s.getsockname()[1])
with tempfile.TemporaryDirectory(prefix="vault-pg-", dir=os.environ["MRR_WORK"]) as tmp:
    d = Path(tmp)
    server, backup = d / "server", d / "backup"
    backup.mkdir(mode=0o700)
    admin, replica, addr = secrets.token_hex(20), secrets.token_hex(20), port()
    (d / "pw").write_text(admin)
    run(pg / "initdb", "-D", server, "-U", "fixture_admin", "--no-locale", "-E", "UTF8",
        "--wal-segsize=1", "--auth=scram-sha-256", "--pwfile", d / "pw")
    run("openssl", "req", "-new", "-x509", "-nodes", "-days", "1", "-newkey", "rsa:2048",
        "-subj", "/CN=127.0.0.1", "-addext", "subjectAltName=IP:127.0.0.1",
        "-keyout", server / "server.key", "-out", server / "server.crt", stderr=subprocess.DEVNULL)
    (server / "server.key").chmod(0o600)
    shutil.copyfile(server / "server.crt", backup / "root.crt")
    (backup / "replica.pgpass").write_text("".join(
        f"127.0.0.1:{addr}:{db}:mrr_ops_replica:{replica}\n" for db in ("mrr", "replication")))
    for f in backup.iterdir():
        f.chmod(0o600)
    def sql(stmt, database="mrr", use_socket=False):
        return run(pg / "psql", "-wXqAt", "-v", "ON_ERROR_STOP=1", "-U", "fixture_admin",
                   "-h", d if use_socket else "127.0.0.1", "-p", addr, "-d", database,
                   input=stmt, env={**os.environ, "PGPASSWORD": admin})
    def stop(db):
        run(pg / "pg_ctl", "-D", db, "-m", "immediate", "-w", "stop")
    run(pg / "pg_ctl", "-w", "-D", server, "-l", d / "pg.log", "-o",
        f"-k {d} -p {addr} -c listen_addresses=127.0.0.1 -c ssl=on -c wal_keep_size=128MB", "start")
    try:
        sql("CREATE DATABASE mrr", "postgres")
        sql(f"""CREATE ROLE mrr_ops_replica LOGIN REPLICATION PASSWORD '{replica}';
           GRANT EXECUTE ON FUNCTION pg_control_system() TO mrr_ops_replica;
           GRANT pg_read_all_stats TO mrr_ops_replica;
           CREATE SCHEMA app;
           GRANT USAGE ON SCHEMA app TO mrr_ops_replica;
           CREATE TABLE app.flyway_schema_history(id int);
           CREATE TABLE app.mr_patient(id int);
           CREATE TABLE proof(v text);
           INSERT INTO proof VALUES ('base');""")
        if os.environ.get("MRR_TEST_SINGLE") == "1":
            sql(";".join("CREATE TABLE app." + table + "(status text,created_at timestamp,migration_status text,task_managed boolean,started_at timestamp, acquired_at timestamp)" for table in ("mr_scan", "mr_ocr_batch", "mrr_archive_manifest", "archive_export_job", "migration_job", "mr_smart_classification_job", "mrr_data_quality_run", "migration_execution_fence")))
            sql("CREATE ROLE business_user LOGIN; GRANT USAGE ON SCHEMA app TO business_user")
            (d / "secrets").mkdir(mode=0o700)
            (d / "admin.pass").write_text(f"127.0.0.1:{addr}:mrr:fixture_admin:{admin}\n")
            (d / "admin.pass").chmod(0o600)
        proc = subprocess.Popen(["go", "test", "-v", "-count=1", "-run", "^TestVaultPostgreSQL16$", "."],
            env={**os.environ, "MRR_VAULT_FIXTURE": tmp, "MRR_VAULT_PORT": addr,"MRR_VAULT_BIN":str(pg)})
        try:
            advanced = False
            for _ in range(350):
                if not advanced and (d / "advance").exists():
                    sql("SELECT pg_create_restore_point('first_switch')")
                    sql("SELECT pg_switch_wal()")
                    sql("SELECT pg_create_restore_point('second_switch')")
                    advanced = True
                if (d / "ready").exists():
                    break
                if proc.poll() is not None:
                    raise SystemExit("backup test failed")
                time.sleep(.2)
            else:
                raise SystemExit("backup did not complete")
            sql("INSERT INTO proof VALUES ('after-full');")
            sql("SELECT pg_switch_wal()")
            sql("SELECT pg_create_restore_point('fixture_after_switch')")
            (d / "committed").touch()
            if proc.wait(timeout=30) != 0:
                raise SystemExit("WAL test failed")
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    finally:
        stop(server)
    base = Path((d / "ready").read_text())
    wal = Path((d / "received").read_text())
    assert base.is_relative_to(backup) and wal.is_relative_to(backup)
    restored = d / "restore"
    restored.mkdir(mode=0o700)
    for name, dest in (("base.tar.gz", restored), ("pg_wal.tar.gz", restored / "pg_wal")):
        with tarfile.open(base / name, "r:gz") as z:
            z.extractall(dest, filter="data")
    shutil.copyfile(base / "backup_manifest", restored / "backup_manifest")
    run(pg / "pg_verifybackup", restored)
    # Only generated fixture files in a private disposable directory.
    for f in wal.glob("*.gz"):
        out = restored / "pg_wal" / f.stem
        if not out.exists():
            with gzip.open(f,"rb") as src, out.open("xb") as dst:
                shutil.copyfileobj(src,dst)
    addr = port()
    run(pg / "pg_ctl", "-D", restored, "-l", d / "replay.log", "-w", "-o",
        f"-k {d} -c listen_addresses='' -p {addr} -c archive_mode=off", "start")
    try:
        if sql("select string_agg(v,',' order by v) from proof",use_socket=True) != "after-full,base":
            raise SystemExit("WAL replay missing post-backup transaction")
        print("Verified physical restore, pg_verifybackup and post-backup transaction replay")
    finally:
        stop(restored)
