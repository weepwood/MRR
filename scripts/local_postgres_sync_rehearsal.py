#!/usr/bin/env python3
"""PG16 synchronous replication rehearsal, private synthetic clusters only."""
import re
import shutil
import statistics
import subprocess
import tempfile
import time
from pathlib import Path

import local_postgres_ha_rehearsal as ha
from local_postgres_ha_rehearsal import Node, require, run, wait_for, fingerprint
from local_postgres_failover_rehearsal import Primary, lsn_int


def sync_ready(primary):
    return primary.sql("select count(*) from pg_stat_replication where sync_state='sync' and state='streaming'") == "1"


def bench(primary, mode, rounds):
    script = ha.ROOT / f"bench-{mode}.sql"
    script.write_text(f"BEGIN;\nSET LOCAL synchronous_commit={mode};\n"
                      "UPDATE ha_counter SET n=n+1 WHERE id=1;\nCOMMIT;\n")
    result, _ = run("pgbench", "-n", "-h", primary.socket, "-p", primary.port,
                    "-U", ha.USER, "-c", 1, "-j", 1, "-t", rounds,
                    "-f", script, "postgres")
    require("number of failed transactions: 0" in result, result)
    require(f"number of transactions actually processed: {rounds}/{rounds}" in result,
            result)
    latency = re.search(r"latency average = ([\d.]+) ms", result)
    tps = re.search(r"tps = ([\d.]+)", result)
    require(latency and tps, result)
    return float(latency.group(1)), float(tps.group(1))


def pending_commit(primary, ident):
    return subprocess.Popen(
        [str(ha.BIN / "psql"), "-X", "-w", "-h", str(primary.socket),
         "-p", str(primary.port), "-U", ha.USER, "-d", "postgres",
         "-At", "-v", "ON_ERROR_STOP=1", "-c",
         f"insert into ha_synthetic values ({ident},md5('{ident}'))"],
        env={**ha.ENV, "PGAPPNAME": "mrr_sync_blocked"},
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)


def exercise():
    a, b = Primary("primary", 15451), Node("standby", 15452)
    run("initdb", "-D", a.data, "-U", ha.USER, "--auth-local=trust",
        "--auth-host=reject", "--no-locale", "--encoding=UTF8")
    a.start()
    a.sql("create table ha_synthetic(id int primary key,payload text not null)")
    a.sql("create table ha_counter(id int primary key,n int not null)")
    a.sql("insert into ha_counter values(1,0)")
    a.sql("insert into ha_synthetic select i,md5(i::text) from generate_series(1,100) i")
    b.clone_from(a)
    a.sql("alter system set synchronous_standby_names='*'")
    a.sql("select pg_reload_conf()")
    wait_for(lambda: sync_ready(a), "synchronous standby")
    require(a.sql("show synchronous_commit") == "on", "remote flush policy not active")
    require(a.sql("show fsync") == "on" and b.sql("show fsync") == "on", "fsync disabled")

    # Same single persistent pgbench client, same update, alternating order.
    results = {"local": [], "on": []}
    for order in (("local","on"),("on","local"),("local","on")):
        for mode in order:
            results[mode].append(bench(a, mode, 200))
    require(a.sql("select n from ha_counter") == "1200", "benchmark count mismatch")
    require(sync_ready(a), "sync standby unavailable after benchmark")
    for mode, values in results.items():
        print(f"PG_SYNC_BENCH mode={mode} tx=600 samples={values} "
              f"median_ms={statistics.median(x[0] for x in values):.3f} "
              f"median_tps={statistics.median(x[1] for x in values):.3f}", flush=True)

    # Actual standby stop; strict commit must wait, not silently return success.
    baseline = a.sql("select pg_current_wal_flush_lsn()")
    wait_for(lambda: b.caught_up(baseline), "baseline replay")
    retained = b.sql("select pg_last_wal_receive_lsn()")
    require(lsn_int(retained) >= lsn_int(baseline), "standby receive below baseline")
    b.stop()
    require(b.fenced(), "standby not stopped")
    wait_for(lambda: a.sql("select count(*) from pg_stat_replication") == "0",
             "standby disconnected")
    started = time.monotonic()
    pending = pending_commit(a, 101)
    try:
        wait_for(lambda: a.sql("select count(*) from pg_stat_activity where "
                              "application_name='mrr_sync_blocked' and wait_event='SyncRep'") == "1",
                 "strict SyncRep wait")
        time.sleep(0.5)
        require(pending.poll() is None, "strict transaction unexpectedly acknowledged")
        blocked = time.monotonic() - started
        # Explicit session-local degradation, never global automatic fallback.
        a.sql("begin; set local synchronous_commit=local; "
              "insert into ha_synthetic select i,md5(i::text) from generate_series(102,111) i; commit")
        degraded = a.sql("select pg_current_wal_flush_lsn()")
        gap = lsn_int(degraded) - lsn_int(retained)
        require(gap > 0, "no potential loss gap")
        require(pending.poll() is None, "degradation released strict transaction")
        require(a.sql("show synchronous_commit") == "on", "global policy downgraded")
        require(a.sql("show synchronous_standby_names") == "*", "sync target removed")
        require(a.sql("select count(*) from ha_synthetic where id between 102 and 111")
                == "10", "local degradation writes missing")
        require(a.sql("select count(*) from pg_stat_activity where "
                      "application_name='mrr_sync_blocked' and wait_event='SyncRep'") == "1",
                "strict wait not preserved")
        b.start()
        wait_for(lambda: sync_ready(a), "sync standby restored")
        out, err = pending.communicate(timeout=15)
        require(pending.returncode == 0 and "INSERT 0 1" in out, f"pending commit failed: {err}")
        recovered = time.monotonic() - started
        wait_for(lambda: b.caught_up(degraded), "degraded transactions recovered")
        require(fingerprint(a) == fingerprint(b), "degraded recovery mismatch")
    finally:
        if pending.poll() is None:
            pending.terminate()
            pending.communicate(timeout=5)

    # No manual catch-up after these strict acknowledgements: crash immediately.
    for ident in range(112, 161):
        a.sql(f"insert into ha_synthetic values({ident},md5('{ident}'))")
    # Last transaction returned under the unchanged remote-flush default.
    crash_at = time.monotonic()
    a.crash()
    wait_for(a.crash_fence, "owned primary crash fence")
    received = b.sql("select pg_last_wal_receive_lsn()")
    require(received, "missing receive LSN")
    wait_for(lambda: b.caught_up(received), "received WAL replay")
    require(b.sql("select pg_is_in_recovery()") == "t" and a.fenced(), "unsafe promotion")
    b.ctl("-w", "-t", "30", "promote")
    # Independent expected digest from generated IDs, not from the failed primary.
    expected = b.sql("select count(*) || ':' || md5(string_agg(i || ':' || md5(i::text), ',' order by i)) from generate_series(1,160) i")
    require(fingerprint(b) == expected, "acknowledged rows lost")
    require(b.sql("select n from ha_counter") == "1200", "benchmark writes lost")
    b.sql("insert into ha_synthetic values(161,md5('161'))")
    rto = time.monotonic() - crash_at
    b.sql("checkpoint")
    require(b.sql("select timeline_id from pg_control_checkpoint()") == "2", "timeline")
    a.sql("select 1", expected=2)
    print(f"PG_SYNC strict_wait=1 blocked_s={blocked:.3f} explicit_degraded_tx=1 "
          f"degraded_rows=10 potential_wal_gap_bytes={gap} strict_still_blocked=1 "
          f"resumed_s={recovered:.3f} restored=1 post_restore_strict_tx=49 "
          f"kill=1 promotion=1 retained={expected} lost_rows=0 lost_counter_updates=0 "
          f"rto_s={rto:.3f} old_endpoint_reject=1", flush=True)


def main():
    require(run("postgres", "--version")[0].startswith("postgres (PostgreSQL) 16."),
            "requires PG16")
    ha.ROOT = Path(tempfile.mkdtemp(prefix="mrr-ha-sync-", dir="/tmp")).resolve()
    print(f"private rehearsal: {ha.ROOT}", flush=True)
    try:
        exercise()
    finally:
        errors = []
        for node in reversed(ha.NODES):
            try:
                if isinstance(node, Primary) and hasattr(node, "proc"):
                    if node.proc.poll() is None:
                        # On failure, stop primary before waiting for strict commits.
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
        print(f"PG_SYNC_CLEANUP nodes={len(ha.NODES)} data_dirs=0 socket_entries=0", flush=True)


if __name__ == "__main__":
    main()
