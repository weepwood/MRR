#!/usr/bin/env python3
"""Double-fault / backup recovery rehearsal; only fresh synthetic PG16 clusters."""
import hashlib
import os
import signal
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

import local_postgres_ha_rehearsal as ha
from local_postgres_ha_rehearsal import Node, require, run, wait_for
from local_postgres_failover_rehearsal import Primary, lsn_int, promote_with_budget
from local_postgres_sync_rehearsal import sync_ready, pending_commit


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def backup(node, name):
    path = ha.ROOT / (name + ".dump")
    run("pg_dump", "-w", "-h", node.socket, "-p", node.port, "-U", ha.USER,
        "-d", "postgres", "-Fc", "-f", path)
    require(path.stat().st_size > 0, "empty backup")
    run("pg_restore", "--list", path)
    return path, digest(path)


def verify(node, rows, batches):
    actual = node.sql("select id,payload from ha_synthetic order by id")
    expected = "\n".join(f"{i}|{hashlib.md5(str(i).encode()).hexdigest()}"
                         for i in range(1, rows + 1))
    require(actual == expected, "row-level mismatch")
    actual_events = node.sql("select batch,first_id,last_id from ha_events order by batch")
    expected_events = ["0|1|100"] + [f"{i}|{101+(i-1)*10}|{100+i*10}"
                                       for i in range(1, batches+1)]
    require(actual_events == "\n".join(expected_events), "event mismatch")
    require(node.sql("select count(*) from ha_events e where "
                     "(select count(*) from ha_synthetic s where s.id between "
                     "e.first_id and e.last_id) <> e.last_id-e.first_id+1") == "0",
            "event coverage mismatch")


def restore(node, path, expected_hash, rows, batches):
    require(digest(path) == expected_hash, "backup hash changed")
    run("initdb", "-D", node.data, "-U", ha.USER, "--auth-local=trust",
        "--auth-host=reject", "--no-locale", "--encoding=UTF8")
    node.start()
    begin = time.monotonic()
    run("pg_restore", "-w", "-h", node.socket, "-p", node.port, "-U", ha.USER,
        "-d", "postgres", "--exit-on-error", "--single-transaction", path)
    verify(node, rows, batches)
    return time.monotonic() - begin


def exercise():
    a, b = Primary("primary", 15461), Node("standby", 15462)
    run("initdb", "-D", a.data, "-U", ha.USER, "--auth-local=trust",
        "--auth-host=reject", "--no-locale", "--encoding=UTF8")
    a.start()
    a.sql("create table ha_synthetic(id int primary key,payload text not null)")
    a.sql("create table ha_events(batch int primary key,first_id int not null,"
          "last_id int not null,check(first_id<=last_id))")
    a.sql("begin; insert into ha_synthetic select i,md5(i::text) "
          "from generate_series(1,100) i; insert into ha_events values(0,1,100); commit")
    b.clone_from(a)
    a.sql("alter system set synchronous_standby_names='*'")
    a.sql("select pg_reload_conf()")
    wait_for(lambda: sync_ready(a), "sync ready")
    require(a.sql("show synchronous_commit") == "on", "not strict")
    old_backup, old_hash = backup(a, "before-outage")
    baseline = a.sql("select pg_current_wal_flush_lsn()")
    wait_for(lambda: b.caught_up(baseline), "baseline replay")
    verify(b, 100, 0)
    retained = b.sql("select pg_last_wal_receive_lsn()")
    require(lsn_int(retained) >= lsn_int(baseline), "missing baseline WAL")
    b.stop()
    wait_for(lambda: a.sql("select count(*) from pg_stat_replication") == "0", "standby stopped")
    last_backup_ack = None
    for batch in range(1, 9):
        first, last = 101+(batch-1)*10, 100+batch*10
        a.sql(f"begin; set local synchronous_commit=local; "
              f"insert into ha_synthetic select i,md5(i::text) from generate_series({first},{last}) i;"
              f"insert into ha_events values({batch},{first},{last}); commit")
        last_ack = time.monotonic()
        if batch == 5:
            last_backup_ack = last_ack
            verify(a, 150, 5)
            fresh_backup, fresh_hash = backup(a, "during-outage")
    verify(a, 180, 8)
    last_lsn = a.sql("select pg_current_wal_flush_lsn()")
    gap = lsn_int(last_lsn) - lsn_int(retained)
    require(gap > 0 and last_backup_ack is not None, "no loss gap")
    require(a.sql("show synchronous_commit") == "on", "global downgrade")
    pending = pending_commit(a, 181)
    try:
        wait_for(lambda: a.sql("select count(*) from pg_stat_activity where "
                              "application_name='mrr_sync_blocked' and wait_event='SyncRep'") == "1",
                 "strict unknown commit")
        require(pending.poll() is None, "strict acknowledgement leaked")
        strict_visible = a.sql("select count(*) from ha_synthetic where id=181")
        require(strict_visible in ("0", "1"), "invalid visibility")
        # Capture exact isolated backend identity before killing its parent.
        backend = int(a.sql("select pid from pg_stat_activity where "
                            "application_name='mrr_sync_blocked' and wait_event='SyncRep'"))
        parent = subprocess.check_output(["/bin/ps", "-p", str(backend), "-o", "ppid="],
                                         text=True).strip()
        require(int(parent) == a.proc.pid, "backend not owned by isolated primary")
        identity_cmd = ["/bin/ps", "-p", str(backend), "-o", "uid=,lstart="]
        identity = subprocess.check_output(identity_cmd, text=True).strip()
        require(int(identity.split()[0]) == os.getuid(), "wrong backend owner")
        crash = time.monotonic()
        a.crash()
        require(a.proc.wait(timeout=5) == -signal.SIGKILL, "wrong crash result")
        # A SyncRep waiter can survive postmaster exit until its client cancels.
        # No successful acknowledgement is accepted; cancel only our own psql.
        time.sleep(0.2)
        client_cancelled = int(pending.poll() is None)
        if client_cancelled:
            pending.terminate()
        out, err = pending.communicate(timeout=15)
        require(pending.returncode != 0 and "INSERT 0 1" not in out,
                "strict transaction incorrectly acknowledged")
        # If the isolated SyncRep backend remains orphaned, terminate only that
        # captured child after revalidating PID, owner and process start time.
        orphan = subprocess.run(identity_cmd, text=True, capture_output=True)
        orphan_killed = 0
        if orphan.returncode == 0:
            require(backend in a.children and orphan.stdout.strip() == identity,
                    "orphan identity changed")
            os.kill(backend, signal.SIGKILL)
            orphan_killed = 1
        wait_for(a.crash_fence, "owned primary crash fence")
    finally:
        if pending.poll() is None:
            pending.terminate()
            pending.communicate(timeout=5)
    a.sql("select 1", expected=2)
    # Observe stale standby, without promoting it under a zero-loss policy.
    b.start()
    require(b.sql("select pg_is_in_recovery()") == "t", "standby changed role")
    verify(b, 100, 0)
    replay = b.sql("select pg_last_wal_replay_lsn()")
    require(replay and lsn_int(replay) < lsn_int(last_lsn), "stale standby not reproduced")
    require(not promote_with_budget(a, b, replay,
                                    lsn_int(last_lsn)-lsn_int(replay), 0),
            "stale standby promoted")
    require(b.sql("select pg_is_in_recovery()") == "t", "rejection changed role")

    # Cold copy of the fenced primary: recover locally durable transactions
    # without restarting its endpoint or treating the copy as a failover target.
    forensic = Node("forensic-copy", 15465)
    require(a.fenced(), "cannot copy unfenced primary")
    shutil.copytree(a.data, forensic.data)
    forensic.start()
    require(forensic.sql("select pg_is_in_recovery()") == "f", "copy recovery failed")
    require(forensic.sql("select count(*) from ha_synthetic") == "181",
            "locally durable strict transaction missing")
    require(forensic.sql("select payload from ha_synthetic where id=181") ==
            hashlib.md5(b"181").hexdigest(), "unknown commit payload mismatch")
    require(forensic.sql("select count(*) from ha_events") == "9", "local events missing")
    forensic.stop()

    # Truncated archive must not be accepted as a usable backup.
    corrupt = ha.ROOT / "truncated.dump"
    corrupt.write_bytes(fresh_backup.read_bytes()[:16])
    require(digest(corrupt) != fresh_hash, "corruption not detected")
    run("pg_restore", "--list", corrupt, expected=1)
    old = Node("restore-old", 15463)
    fresh = Node("restore-fresh", 15464)
    old_restore = restore(old, old_backup, old_hash, 100, 0)
    fresh_restore = restore(fresh, fresh_backup, fresh_hash, 150, 5)
    require(fresh.sql("select count(*) from ha_synthetic where id between 151 and 180") == "0",
            "post-backup writes unexpectedly present")
    require(fresh.sql("select count(*) from ha_synthetic where id=181") == "0",
            "unknown commit silently accepted")
    fresh.sql("begin; insert into ha_synthetic values(10001,'restore-proof'); commit")
    require(fresh.sql("select payload from ha_synthetic where id=10001") == "restore-proof",
            "restore not writable")
    rto = time.monotonic() - crash
    print(f"PG_DOUBLE_FAULT standby_stop=1 primary_kill=1 strict_unknown=1 "
          f"degraded_ack_tx=8 ack_rows=180 stale_rows=100 strict_promotion_reject=1 "
          f"stale_wal_gap={gap} old_backup_rows=100 old_lost_tx=8 old_lost_rows=80 "
          f"fresh_backup_rows=150 fresh_lost_tx=3 fresh_lost_rows=30 "
          f"fresh_ack_span_s={last_ack-last_backup_ack:.3f} "
          f"old_events=1 fresh_events=6 corrupt_reject=1 unknown_not_adopted=1 "
          f"strict_precrash_visible={strict_visible} client_cancelled={client_cancelled} orphan_killed={orphan_killed} forensic_rows=181 forensic_unknown=1 "
          f"old_restore_s={old_restore:.3f} fresh_restore_s={fresh_restore:.3f} "
          f"exercise_rto_s={rto:.3f} old_sha256={old_hash} fresh_sha256={fresh_hash}",
          flush=True)


def main():
    require(run("postgres", "--version")[0].startswith("postgres (PostgreSQL) 16."),
            "requires PG16")
    ha.ROOT = Path(tempfile.mkdtemp(prefix="mrr-ha-double-", dir="/tmp")).resolve()
    print(f"private rehearsal: {ha.ROOT}", flush=True)
    try:
        exercise()
    finally:
        errors = []
        for node in reversed(ha.NODES):
            try:
                if isinstance(node, Primary) and hasattr(node, "proc"):
                    if node.proc.poll() is None:
                        node.stop()
                        node.proc.wait(timeout=10)
                    elif node.proc.returncode != 0:
                        require(node.crash_fence(), "crashed primary not fenced")
                elif (node.data / "postmaster.pid").exists():
                    node.stop()
                if node.data.exists():
                    if (node.data / "PG_VERSION").exists():
                        node.stopped()
                    require(not any(node.socket.iterdir()), "socket residue")
                    shutil.rmtree(node.data)
                require(not any(node.socket.iterdir()), "socket residue")
            except Exception as exc:
                errors.append(str(exc))
        require(not errors, f"cleanup incomplete: {errors}")
        # Archive bytes are synthetic but still clean up; retain private logs only.
        for path in ha.ROOT.glob("*.dump"):
            path.unlink()
        print(f"PG_DOUBLE_CLEANUP nodes={len(ha.NODES)} data_dirs=0 socket_entries=0 dumps=0",
              flush=True)


if __name__ == "__main__":
    main()
