#!/usr/bin/env python3
"""PG16 selective compensation rehearsal; fresh private synthetic clusters only."""
import json
import hashlib
import shutil
import tempfile
import time
from pathlib import Path

import local_postgres_ha_rehearsal as ha
from local_postgres_ha_rehearsal import Node, require, run, wait_for
from local_postgres_pitr_rehearsal import append_config, archive_switch, hashes, prepare_restore

SCHEMA = """
create table r(id int primary key, payload text not null);
create table im(id int primary key, rid int not null references r on delete cascade, payload text not null);
create table epoch(id int primary key, n int not null);
create table event(id int primary key, action text not null);
create function snap(k int) returns jsonb language sql stable as $$
 select jsonb_build_object('epoch',(select n from epoch where id=k),
 'record',(select to_jsonb(r) from r where id=k),
 'images',coalesce((select jsonb_agg(to_jsonb(im) order by id) from im where rid=k),'[]'::jsonb))
$$;
"""
STAGING = """
create table candidate(id int primary key, pre jsonb not null, post jsonb not null);
create table decision(id int primary key references candidate, status text not null,
 observed jsonb not null, result jsonb not null);
create table attempt(id int primary key, action text not null);
"""
# A deliberately conservative whole-aggregate fence, not production SQL.
# The table locks serialize observation, child-key checks and writes in this tiny fixture.
APPLY = """
lock table r, im, epoch, candidate, decision, attempt in exclusive mode;
do $$
declare c record; actual jsonb; outcome text;
begin
 if exists(select 1 from attempt where id=4 and action='committed') then return; end if;
 for c in select * from candidate order by id loop
  actual := snap(c.id);
  if actual is distinct from c.post then
   outcome := 'stale';
  elsif exists(select 1 from jsonb_array_elements(c.pre->'images') j
               join im on im.id=(j->>'id')::int where im.rid<>c.id) then
   outcome := 'child-key-conflict';
  else
   if c.post->'record' = 'null'::jsonb then
    insert into r select * from jsonb_populate_record(null::r,c.pre->'record');
    insert into im select * from jsonb_populate_recordset(null::im,c.pre->'images');
    outcome := 'restored';
   else
    update r set payload=c.pre->'record'->>'payload' where id=c.id;
    outcome := 'corrected';
   end if;
   update epoch set n=n+1 where id=c.id;
  end if;
  insert into decision values(c.id,outcome,actual,snap(c.id));
  {inject}
 end loop;
 insert into attempt values(4,'committed');
end $$;
"""


def sql_literal(s):
    return "'" + s.replace("'", "''") + "'"


def rows(node, table):
    return json.loads(node.sql(f"select coalesce(jsonb_agg(to_jsonb(t) order by id),'[]') from {table} t"))


def snapshot(node):
    return {t: rows(node, t) for t in ('r','im','epoch','event')}


def restore_paused(name, port, base, archive, target):
    node = Node(name, port)
    prepare_restore(node, base, archive, target)
    node.start()
    wait_for(lambda: node.sql("select pg_get_wal_replay_pause_state()") == "paused", name)
    require(node.sql("select pg_is_in_recovery()") == "t", "not in recovery")
    require("25006" in node.sql("insert into event values(99,'invalid')", expected=1), "writable evidence")
    return node


def exercise():
    start = time.monotonic()
    archive = ha.ROOT / "archive"
    archive.mkdir(mode=0o700)
    source = Node("source", 15481)
    run("initdb","-D",source.data,"-U",ha.USER,"--auth-local=trust","--auth-host=reject","--no-locale","--encoding=UTF8")
    append_config(source.data, f"""archive_mode=on
archive_command='if test -f {archive}/%f; then cmp %p {archive}/%f; else cp %p {archive}/%f.tmp && mv {archive}/%f.tmp {archive}/%f; fi'
timezone='UTC'
""")
    source.start()
    source.sql(SCHEMA)
    source.sql("""begin; insert into r select i,'record-'||i from generate_series(1,20)i;
    insert into im select i,i,'image-'||i from generate_series(1,20)i;
    insert into epoch select i,1 from generate_series(1,20)i;
    insert into event values(1,'initial'); commit""")
    base = ha.ROOT / "base"
    run("pg_basebackup","-w","-h",source.socket,"-p",source.port,"-U",ha.USER,"-D",base,"-X","stream","-c","fast")
    run("pg_verifybackup",base)
    source.sql("checkpoint")  # ensure WAL after the base backup before switching
    pre_expected = snapshot(source)
    pre_time = source.sql("select clock_timestamp()::text")
    archive_switch(source,archive)
    time.sleep(.05)
    source.sql("""begin; delete from r where id<=6;
    update r set payload='wrong' where id between 7 and 12;
    update epoch set n=2 where id<=12;
    insert into event values(2,'mistake'); commit""")
    post_expected = snapshot(source)
    post_time = source.sql("select clock_timestamp()::text")
    archive_switch(source,archive)
    time.sleep(.05)
    # Later legitimate writes: reused identity, occupied child key, edit, deletion,
    # ABA, image-only edit, unrelated edit and five newly inserted aggregates.
    source.sql("""begin; insert into r select i,'later-'||i from generate_series(21,25)i;
    insert into im select i,i,'later-image-'||i from generate_series(21,25)i;
    insert into epoch select i,1 from generate_series(21,25)i;
    insert into r values(2,'reused'); insert into im values(2,2,'reused-image');
    insert into im values(3,21,'new-child');
    update r set payload='legitimate' where id=8;
    delete from r where id=9;
    update r set payload='temporary' where id=10; update r set payload='wrong' where id=10;
    update im set payload='legitimate-image' where id=11;
    update r set payload='unrelated-edit' where id=13;
    update epoch set n=n+1 where id in (2,8,9,11,13,21);
    update epoch set n=n+2 where id=10;
    insert into event values(3,'later-normal'); commit""")
    archive_switch(source,archive)
    archived = hashes(archive)
    require(len(archived)>=3 and not list(archive.glob("*.tmp")), "archive incomplete")
    before = restore_paused("before",15482,base,archive,pre_time)
    after = restore_paused("after",15483,base,archive,post_time)
    require(snapshot(before)==pre_expected and snapshot(after)==post_expected,"PITR mismatch")
    source.sql(STAGING)
    for i in range(1,13):
        p = before.sql(f"select snap({i})")
        q = after.sql(f"select snap({i})")
        require(p!=q,"candidate lacks change")
        source.sql(f"insert into candidate values({i},{sql_literal(p)}::jsonb,{sql_literal(q)}::jsonb)")
    # Confirm the exact plan before a later legitimate write invalidates one candidate.
    require(source.sql("select string_agg(id::text,',' order by id) from candidate where snap(id)=post")=="1,3,4,5,6,7,12","preview")
    source.sql("""begin; update r set payload='late-edit' where id=12;
    update epoch set n=n+1 where id=12; insert into event values(4,'after-preview'); commit""")
    live = snapshot(source)
    observed = {i: json.loads(source.sql(f"select snap({i})")) for i in range(1,13)}
    # Independent expected complete final rows, no deriving decisions from the SQL algorithm.
    expected = json.loads(json.dumps(live))
    for i in (1,4,5,6):
        expected['r'].append({'id':i,'payload':f'record-{i}'})
        expected['im'].append({'id':i,'rid':i,'payload':f'image-{i}'})
    for row in expected['r']:
        if row['id']==7:
            row['payload']='record-7'
    for row in expected['epoch']:
        if row['id'] in (1,4,5,6,7):
            row['n']=3
    for t in expected:
        expected[t].sort(key=lambda x:x['id'])
    source.sql("insert into attempt values(1,'intent')")
    fail = APPLY.replace("{inject}","raise exception 'injected after first decision';")
    require("injected after first decision" in source.sql("begin;"+fail+"commit", expected=1),"fault not observed")
    require(snapshot(source)==live and not rows(source,'decision'),"partial rollback")
    require(rows(source,'attempt')==[{'id':1,'action':'intent'}],"rollback audit residue")
    source.sql("insert into attempt values(2,'failed')")
    source.sql("insert into attempt values(3,'intent')")
    apply = APPLY.replace("{inject}","")
    begin=time.monotonic()
    source.sql("begin;"+apply+"commit")
    elapsed=time.monotonic()-begin
    require(snapshot(source)==expected,"full live reconciliation failed")
    decisions=rows(source,'decision')
    want={1:'restored',2:'stale',3:'child-key-conflict',4:'restored',5:'restored',6:'restored',
          7:'corrected',8:'stale',9:'stale',10:'stale',11:'stale',12:'stale'}
    require({d['id']:d['status'] for d in decisions}==want,"decision mismatch")
    for d in decisions:
        i=d['id']
        require(d['observed']==observed[i],"audit observation mismatch")
        require(d['result']==json.loads(source.sql(f"select snap({i})")),"audit result mismatch")
        if d['status'] in ('stale','child-key-conflict'):
            require(d['observed']==d['result'],"conflict changed")
        else:
            require(d['observed']==json.loads(after.sql(f"select snap({i})")),"observed mismatch")
            p=json.loads(before.sql(f"select snap({i})"))
            require(d['result']['record']==p['record'] and d['result']['images']==p['images'],"restored evidence mismatch")
            require(d['result']['epoch']==3,"nonmonotonic generation")
    attempts=rows(source,'attempt')
    require(attempts==[{'id':1,'action':'intent'},{'id':2,'action':'failed'},
                       {'id':3,'action':'intent'},{'id':4,'action':'committed'}],"attempt audit mismatch")
    source.sql("begin;"+apply+"commit")
    require(snapshot(source)==expected and rows(source,'decision')==decisions and rows(source,'attempt')==attempts,"replay changed state")
    require(source.sql("select count(*) from im left join r on im.rid=r.id where r.id is null")=="0","orphan")
    require(snapshot(before)==pre_expected and snapshot(after)==post_expected,"evidence mutated")
    run("pg_verifybackup",base)
    final_archived=hashes(archive)
    require(all(final_archived.get(k)==v for k,v in archived.items()),"archived evidence mutated")
    digest=hashlib.sha256(json.dumps(expected,sort_keys=True).encode()).hexdigest()
    print(f"PG_COMPENSATION candidates={len(decisions)} restored=4 corrected=1 conflicts=7 later_adds=5 "
          f"records={len(expected['r'])} images={len(expected['im'])} epochs={len(expected['epoch'])} "
          f"original_events=4 decisions=12 attempt_events=4 rollback=1 replay_noop=1 read_only_reject=2 "
          f"orphan=0 backup_verified=2 archive_unchanged={len(archived)} state_sha256={digest} apply_s={elapsed:.3f} total_s={time.monotonic()-start:.3f}",flush=True)


def main():
    require(run("postgres","--version")[0].startswith("postgres (PostgreSQL) 16."),"requires PG16")
    ha.ROOT=Path(tempfile.mkdtemp(prefix="mrr-ha-compensation-",dir="/tmp")).resolve()
    print(f"private rehearsal: {ha.ROOT}",flush=True)
    try:
        exercise()
    finally:
        for node in reversed(ha.NODES):
            if (node.data/"postmaster.pid").exists():
                node.stop()
            elif (node.data/"PG_VERSION").exists():
                node.stopped()
            require(not any(node.socket.iterdir()),"socket residue")
            if node.data.exists():
                shutil.rmtree(node.data)
        for name in ("base","archive"):
            path=ha.ROOT/name
            if path.exists():
                shutil.rmtree(path)
        print(f"PG_COMPENSATION_CLEANUP nodes={len(ha.NODES)} data_dirs=0 socket_entries=0 archives=0 base=0",flush=True)


if __name__=="__main__":
    main()
