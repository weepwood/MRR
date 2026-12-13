#!/usr/bin/env python3
"""Opt-in PG16 PITR rehearsal, only fresh private synthetic clusters."""
import hashlib
import re
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

import local_postgres_ha_rehearsal as ha
from local_postgres_ha_rehearsal import Node, require, run, wait_for


def append_config(data, settings):
    with (data / "postgresql.conf").open("a") as f:
        f.write("\n" + settings + "\n")


def wal_files(archive):
    return sorted(p for p in archive.iterdir() if re.fullmatch("[0-9A-F]{24}", p.name))


def hashes(archive):
    return {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in wal_files(archive)}


def archive_switch(primary, archive):
    name = primary.sql("select pg_walfile_name(pg_current_wal_insert_lsn())")
    primary.sql("select pg_switch_wal()")
    wait_for(lambda: (archive / name).is_file() and
             (archive / name).stat().st_size == 16 * 1024 * 1024, "archive " + name)
    return name


def verify(node, ids, modified, events):
    expected = "\n".join(f"{i}|{'wrong' if i in modified else 'record-'+str(i)}"
                         for i in ids)
    require(node.sql("select id,payload from pitr_record order by id") == expected,
            "record mismatch")
    require(node.sql("select id,record_id,payload from pitr_image order by id") ==
            "\n".join(f"{i}|{i}|image-{i}" for i in ids), "image mismatch")
    require(node.sql("select id,action from pitr_event order by id") ==
            "\n".join(f"{i}|{action}" for i, action in enumerate(events, 1)),
            "event mismatch")
    require(node.sql("select count(*) from pitr_image i left join pitr_record r "
                     "on i.record_id=r.id where r.id is null") == "0", "orphan image")


def prepare_restore(node, base, archive, target):
    shutil.copytree(base, node.data)
    require(not (node.data / "standby.signal").exists(), "unexpected standby config")
    require(not (node.data / "postmaster.pid").exists(), "unexpected PID")
    # Disable archiving from restored instances and any upstream connection.
    append_config(node.data, f"""archive_mode = off
restore_command = 'cp {archive}/%f %p'
primary_conninfo = ''
recovery_target_time = '{target}'
recovery_target_inclusive = on
recovery_target_timeline = '1'
recovery_target_action = 'pause'
""")
    (node.data / "recovery.signal").touch()


def restore(node, base, archive, target, ids, modified, events):
    begin = time.monotonic()
    prepare_restore(node, base, archive, target)
    node.start()
    wait_for(lambda: node.sql("select pg_get_wal_replay_pause_state()") == "paused",
             "recovery target pause")
    require(node.sql("select pg_is_in_recovery()") == "t", "not recovery")
    verify(node, ids, modified, events)
    require("25006" in node.sql("insert into pitr_record values(9999,'invalid')", expected=1),
            "paused recovery writable")
    # Only the isolated verified copy is permitted to exit recovery.
    node.sql("select pg_wal_replay_resume()")
    wait_for(lambda: node.sql("select pg_is_in_recovery()") == "f", "finish recovery")
    verify(node, ids, modified, events)
    node.sql("checkpoint")
    require(node.sql("select timeline_id from pg_control_checkpoint()") == "2", "timeline")
    elapsed = time.monotonic() - begin
    node.stop()
    return elapsed


def reject_target(node, base, archive, target):
    prepare_restore(node, base, archive, target)
    opts = f"-p {node.port} -k {node.socket} -c listen_addresses='' -c unix_socket_permissions=0700"
    result = subprocess.run([str(ha.BIN / "pg_ctl"), "-D", str(node.data),
                             "-l", str(node.log), "-o", opts, "-w", "-t", "15", "start"],
                            env=ha.ENV, capture_output=True, text=True, timeout=25)
    require(result.returncode in (0,1), "unexpected startup result")
    wait_for(node.fenced, "unreachable target stopped")
    require("recovery ended before configured recovery target was reached" in node.log.read_text(),
            "missing target rejection evidence")


def exercise():
    archive = ha.ROOT / "archive"
    archive.mkdir(mode=0o700)
    a = Node("source", 15471)
    run("initdb", "-D", a.data, "-U", ha.USER, "--auth-local=trust",
        "--auth-host=reject", "--no-locale", "--encoding=UTF8")
    append_config(a.data, f"""archive_mode = on
archive_command = 'if test -f {archive}/%f; then cmp %p {archive}/%f; else cp %p {archive}/%f.tmp && mv {archive}/%f.tmp {archive}/%f; fi'
timezone = 'UTC'
""")
    a.start()
    require(a.sql("show archive_mode") == "on", "archiving disabled")
    a.sql("create table pitr_record(id int primary key,payload text not null); "
          "create table pitr_image(id int primary key,record_id int references "
          "pitr_record(id) on delete cascade,payload text not null); "
          "create table pitr_event(id int primary key,action text not null)")
    a.sql("begin; insert into pitr_record select i,'record-'||i from generate_series(1,100)i; "
          "insert into pitr_image select i,i,'image-'||i from generate_series(1,100)i; "
          "insert into pitr_event values(1,'initial'); commit")
    base = ha.ROOT / "base"
    run("pg_basebackup", "-w", "-h", a.socket, "-p", a.port, "-U", ha.USER,
        "-D", base, "-X", "stream", "-c", "fast")
    run("pg_verifybackup", base)
    manifest_hash = hashlib.sha256((base / "backup_manifest").read_bytes()).hexdigest()
    a.sql("begin; insert into pitr_record select i,'record-'||i from generate_series(101,120)i; "
          "insert into pitr_image select i,i,'image-'||i from generate_series(101,120)i; "
          "insert into pitr_event values(2,'normal-add'); commit")
    verify(a, range(1,121), set(), ["initial","normal-add"])
    before = a.sql("select clock_timestamp()::text")
    first_wal = archive_switch(a, archive)
    time.sleep(0.05)
    a.sql("begin; delete from pitr_record where id<=30; "
          "update pitr_record set payload='wrong' where id between 31 and 40; "
          "insert into pitr_event values(3,'mistake'); commit")
    verify(a, range(31,121), set(range(31,41)), ["initial","normal-add","mistake"])
    after = a.sql("select clock_timestamp()::text")
    second_wal = archive_switch(a, archive)
    time.sleep(0.05)
    a.sql("begin; insert into pitr_record select i,'record-'||i from generate_series(121,125)i; "
          "insert into pitr_image select i,i,'image-'||i from generate_series(121,125)i; "
          "insert into pitr_event values(4,'later-add'); commit")
    verify(a, range(31,126), set(range(31,41)), ["initial","normal-add","mistake","later-add"])
    third_wal = archive_switch(a, archive)
    future = a.sql("select (clock_timestamp()+interval '1 day')::text")
    require(len({first_wal,second_wal,third_wal}) == 3, "not distinct WAL")
    a.stop()
    original = hashes(archive)
    require(len(original) >= 3, "missing archive segments")
    require(not list(archive.glob("*.tmp")), "partial archive")
    pre = Node("before", 15472)
    post = Node("after", 15473)
    pre_time = restore(pre, base, archive, before, range(1,121), set(), ["initial","normal-add"])
    post_time = restore(post, base, archive, after, range(31,121), set(range(31,41)),
                        ["initial","normal-add","mistake"])
    # A future target cannot silently promote at the end of available WAL.
    bad = Node("unreachable", 15474)
    reject_target(bad, base, archive, future)
    # Omit exactly the segment containing the erroneous transaction from a copy.
    gap_archive = ha.ROOT / "gap-archive"
    gap_archive.mkdir(mode=0o700)
    for p in wal_files(archive):
        if p.name != second_wal:
            shutil.copy2(p, gap_archive / p.name)
    require(set(hashes(gap_archive)) == set(original) - {second_wal}, "wrong gap")
    require(not (base / "pg_wal" / second_wal).exists(), "base can mask missing WAL")
    gap_node = Node("missing-wal", 15475)
    reject_target(gap_node, base, gap_archive, after)
    require(hashes(archive) == original, "archive mutated during recovery")
    run("pg_verifybackup", base)
    print(f"PG_PITR segments={len(original)} archive_bytes={sum(p.stat().st_size for p in wal_files(archive))} "
          f"base_verified=2 manifest_sha256={manifest_hash} before={before!r} after={after!r} "
          f"before_records=120 before_images=120 before_events=2 "
          f"after_records=90 after_images=90 after_events=3 "
          f"rollback_deleted=30 rollback_modified=10 later_excluded=5 "
          f"read_only_reject=2 unreachable_reject=1 missing_wal_reject=1 orphan_rows=0 archive_unchanged=1 "
          f"before_restore_s={pre_time:.3f} after_restore_s={post_time:.3f}", flush=True)


def main():
    require(run("postgres", "--version")[0].startswith("postgres (PostgreSQL) 16."),
            "requires PG16")
    ha.ROOT = Path(tempfile.mkdtemp(prefix="mrr-ha-pitr-", dir="/tmp")).resolve()
    print(f"private rehearsal: {ha.ROOT}", flush=True)
    try:
        exercise()
    finally:
        errors = []
        for node in reversed(ha.NODES):
            try:
                if node.data.exists():
                    if (node.data / "postmaster.pid").exists():
                        node.stop()
                    elif (node.data / "PG_VERSION").exists():
                        node.stopped()
                    require(not any(node.socket.iterdir()), "socket residue")
                    shutil.rmtree(node.data)
                require(not any(node.socket.iterdir()), "socket residue")
            except Exception as exc:
                errors.append(str(exc))
        require(not errors, f"cleanup incomplete: {errors}")
        for name in ("base","archive","gap-archive"):
            path = ha.ROOT / name
            if path.exists():
                shutil.rmtree(path)
        print(f"PG_PITR_CLEANUP nodes={len(ha.NODES)} data_dirs=0 socket_entries=0 archives=0 base=0",
              flush=True)


if __name__ == "__main__":
    main()
