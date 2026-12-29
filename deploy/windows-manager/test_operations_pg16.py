"""Run only against two disposable PostgreSQL 16 clusters on loopback."""
from pathlib import Path
import argparse
from tempfile import TemporaryDirectory
from contextlib import closing
import socket, os, secrets, subprocess

home=Path(__file__).resolve().parent

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--bin',required=True,type=Path)
    pg=parser.parse_args().bin.resolve(strict=True)
    if ' 16.' not in subprocess.check_output([pg/'initdb','--version'],text=True):
        raise SystemExit('PostgreSQL 16 required')
    for name in list(os.environ):
        if name.startswith('PG'):
            os.environ.pop(name)
    def run(args, **kw):
        return subprocess.run([str(i) for i in args],check=True,**kw)
    with TemporaryDirectory(prefix='mrr-operations-') as name:
        d=Path(name)
        with closing(socket.socket()) as sock:
            sock.bind(('127.0.0.1',0))
            port=str(sock.getsockname()[1])
        pw=secrets.token_urlsafe(30)
        (d/'pw').write_text(pw+'\n')
        run([pg/'initdb','-D',d/'data','-U','mrr_builder','--no-locale','-E','UTF8','-A','scram-sha-256','--pwfile',d/'pw'],stdout=subprocess.DEVNULL)
        ctl=[pg/'pg_ctl','-D',d/'data','-w']
        run(ctl+['-l',d/'pg.log','-o',f"-p {port} -h 127.0.0.1 -c unix_socket_directories='' -c log_statement=none",'start'])
        try:
            def sql(db,stmt):
                run([pg/'psql','-Xq','-v','ON_ERROR_STOP=1','-U','mrr_builder','-h','127.0.0.1','-p',port,'-d',db],env={**os.environ,'PGPASSWORD':pw},input=stmt,text=True)
            rolepw=secrets.token_urlsafe(30)
            sql('postgres',f"CREATE ROLE mrr_ops_read LOGIN PASSWORD '{rolepw}'; CREATE ROLE mrr_ops_backup LOGIN PASSWORD '{rolepw}'; CREATE DATABASE demo;")
            sql('demo','''CREATE SCHEMA app; SET search_path=app;
                CREATE TABLE flyway_schema_history(success boolean); INSERT INTO flyway_schema_history VALUES (true);
                CREATE TABLE mr_patient(id int); INSERT INTO mr_patient VALUES (10);
                CREATE TABLE archive_export_job(status text, created_at timestamp);
                CREATE TABLE mr_ocr_batch(status text, created_at timestamp); INSERT INTO mr_ocr_batch VALUES ('PAUSED',now());
                CREATE TABLE migration_job(status text, created_at timestamp);
                CREATE TABLE mr_scan(migration_status text);
                CREATE TABLE mr_smart_classification_job(status text, created_at timestamp);
                CREATE TABLE mrr_archive_manifest(status text, created_at timestamp);
                CREATE TABLE mrr_data_quality_run(task_managed bool, status text, started_at timestamp);
                CREATE TABLE migration_execution_fence(acquired_at timestamp); INSERT INTO migration_execution_fence VALUES (now());
                GRANT USAGE ON SCHEMA app TO mrr_ops_read,mrr_ops_backup;
                GRANT SELECT ON ALL TABLES IN SCHEMA app TO mrr_ops_backup;
                GRANT SELECT ON archive_export_job,mr_ocr_batch,migration_job,mr_scan,mr_smart_classification_job,mrr_archive_manifest,mrr_data_quality_run,migration_execution_fence TO mrr_ops_read;
                ''')
            env={**os.environ,'MRR_TEST_PGBIN':str(pg.resolve()),'MRR_TEST_EPHEMERAL_PORT':port,'MRR_TEST_EPHEMERAL_SECRET':rolepw}
            run(['go','test','-count=1','-run','^TestIsolatedOperations$','-v','.'],cwd=home,env=env)
            sql('demo',"""DO $$ BEGIN
                IF (SELECT count(*) FROM app.mr_patient WHERE id=10)<>1
                            OR (SELECT count(*) FROM pg_database WHERE NOT datistemplate)<>2
                THEN RAISE EXCEPTION 'unexpected source change'; END IF;
                END $$;""")
        finally:
            run(ctl+['stop','-m','fast'])


if __name__ == "__main__":
    main()
