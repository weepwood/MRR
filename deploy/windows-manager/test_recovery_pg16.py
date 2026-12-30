"""Disposable PG16. Source on a private socket, isolated replay on loopback only."""
from pathlib import Path
import os, re, subprocess, tempfile, time, secrets, hashlib, hmac, shutil
pg=Path(os.environ['PG16']).resolve(strict=True)
here=Path(os.environ['MRR_WORK']).resolve()
# pg_ctl parses the socket path as an option. Keep long or quoted work paths out of it.
socket_parent = here if os.environ.get("MRR_CACHE_ROOT") and re.fullmatch(r'/[a-zA-Z0-9_./-]{1,58}', str(here)) else Path('/tmp')
with tempfile.TemporaryDirectory(prefix="pitr15-",dir=here) as tmp, tempfile.TemporaryDirectory(prefix='mrr-socket-',dir=socket_parent) as sock:
 d=Path(tmp)
 pw=secrets.token_hex(24)
 env={'PATH':'/usr/bin:/bin','PGHOST':sock,'PGPORT':'56472','PGDATABASE':'postgres','PGUSER':'mrr_test','PGPASSWORD':pw,'LC_ALL':'C','PGCONNECT_TIMEOUT':'3','PGTZ':'Asia/Shanghai'}
 def run(name,*a):
  return subprocess.run([pg/name,*a],env=env,cwd=d,check=True,stdout=subprocess.PIPE,text=True,timeout=45).stdout.strip()
 def sql(s):
  return run('psql','-XqAtw','-v','ON_ERROR_STOP=1','-c',s)
 version=run('postgres','-V')
 if ' 16.' not in version:raise SystemExit('PG16 required')
 print(version,flush=True)
 def start(db):
  run('pg_ctl','-D',db,'-l',d/(db.name+'.log'),'-w','-t','20','-o',f"-c listen_addresses='' -p 56472 -k {sock} -c archive_mode=off -c track_commit_timestamp=on -c hot_standby=on -c wal_keep_size=48MB",'start')
 def stop(db):
  if (db/'postmaster.pid').exists():
   run('pg_ctl','-D',db,'-m','fast','-w','stop')
 src=d/'source'
 (d/'pw').write_text(pw)
 run('initdb','-D',src,'--auth=scram-sha-256','--pwfile',d/'pw','-U','mrr_test','-E','UTF8','--no-locale','--wal-segsize=1')
 stream=None
 wals=d/'receive';wals.mkdir()
 try:
  start(src)
  sql("CREATE DATABASE mrr")
  env['PGDATABASE']='mrr'
  sql(f"CREATE ROLE mrr_local_replica LOGIN REPLICATION PASSWORD '{pw}'; CREATE SCHEMA app; GRANT pg_read_all_stats TO mrr_local_replica; GRANT EXECUTE ON FUNCTION pg_catalog.pg_control_system() TO mrr_local_replica; GRANT USAGE ON SCHEMA app TO mrr_local_replica; CREATE TABLE app.mr_patient(id int); CREATE TABLE app.flyway_schema_history(success boolean);")
  (d/'secrets').mkdir(mode=0o700)
  f=d/'secrets/local-replica.pgpass'
  f.write_text(f'127.0.0.1:56472:mrr:mrr_local_replica:{pw}\n')
  f.chmod(0o600)
  system=sql('select (pg_control_system()).system_identifier')
  oid=sql("select oid from pg_database where datname='mrr'")
  sql("CREATE TABLE sandbox(id int primary key); GRANT SELECT ON public.sandbox TO mrr_local_replica; INSERT INTO sandbox VALUES (1);")
  # Fixture only. Model independently copied objects and an escrowed synthetic key.
  assets=d/'assets'; assets.mkdir(mode=0o700)
  escrow=d/'escrow'; escrow.mkdir(mode=0o700)
  image=b'synthetic-image-v1'
  config=b'synthetic-store-v1'
  key=secrets.token_bytes(32)
  (assets/'image.bin').write_bytes(image)
  (assets/'store.conf').write_bytes(config)
  (escrow/'test.key').write_bytes(key)
  (escrow/'test.key').chmod(0o600)
  shutil.copytree(assets,d/'media')
  tag=hmac.new(key,image+b'\0'+config,hashlib.sha256).hexdigest()
  sql(f"""CREATE TABLE asset_revision(id int primary key, signature text);
          CREATE TABLE asset_event(seq int primary key, action text);
          GRANT SELECT ON asset_revision,asset_event TO mrr_local_replica;
          INSERT INTO asset_revision VALUES(1,'{tag}');
          INSERT INTO asset_event VALUES(1,'saved')""")
  stream=subprocess.Popen([pg/'pg_receivewal','-D',wals,'--no-loop','--synchronous','-Z','gzip:3','-w'],env=env,stdout=subprocess.DEVNULL)
  for i in range(50):
   if sql("SELECT count(*) FROM pg_stat_replication WHERE state='streaming'")=='1':break
   time.sleep(.1)
  else: raise AssertionError("receiver not attached")
  base_started=time.monotonic()
  run("pg_basebackup","-D",d/'base','-Ft','-Xstream','--no-slot','--compress=client-gzip:6','--manifest-checksums=SHA256','--checkpoint=fast','-w')
  sql("SELECT pg_switch_wal()")
  print('Full backup seconds',round(time.monotonic()-base_started,3),flush=True)
  sql("INSERT INTO sandbox VALUES (2); INSERT INTO asset_event VALUES(2,'verified')")
  time.sleep(1.1)
  target=int(time.time())+1
  time.sleep(1.2)
  txn=sql("DELETE FROM asset_revision; INSERT INTO asset_event VALUES(3,'deleted'); DELETE FROM sandbox WHERE id=1 RETURNING pg_current_xact_id()")
  assert txn.isdigit()
  when=sql("SELECT pg_xact_commit_timestamp('"+txn+"'::xid)")
  sql("INSERT INTO sandbox VALUES (3)")
  srcIDs=sql("SELECT string_agg(id::text,',' order by id) FROM sandbox")
  assert srcIDs=='2,3'
  assert sql("SELECT count(*) FROM asset_revision")=='0'
  assert sql("SELECT action FROM asset_event WHERE seq=3")=='deleted'
  shutil.rmtree(assets)
  shutil.copytree(d/'media',d/'restored')
  segment=sql("SELECT pg_walfile_name(pg_current_wal_lsn())")
  sql("SELECT pg_switch_wal()")
  sql('SELECT pg_create_restore_point(\'pitr_synthetic_end\')')
  for _ in range(120):
   if (wals/(segment+'.gz')).exists():break
   time.sleep(.1)
  else:raise AssertionError('no completed WAL')
  (d/'synthetic-only').write_text(f'{system} {oid} {target}')
  print('Recovery target UTC',time.strftime('%Y-%m-%dT%H:%M:%SZ',time.gmtime(target)),flush=True)
  print('Source after delete and later insert',srcIDs,'commit',when,flush=True)
 finally:
  if stream:
   stream.terminate()
   stream.wait(timeout=10)
  stop(src)

 for f in [d/'base',d/'receive']:
  f.chmod(0o700)
  for c in f.iterdir():c.chmod(0o600)
 try:
  subprocess.run(['go','test','-v','-count=1','-run','^TestRecoveryFixture$','.'],check=True,env={**os.environ,'MRR_RECOVERY_FIXTURE':str(d),'MRR_RECOVERY_BIN':str(pg)})
 finally:
  for trial in ['trial','wrong-identity']:
   stop(d/trial/'data')
