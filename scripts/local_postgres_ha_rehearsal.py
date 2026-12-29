#!/usr/bin/env python3
"""Opt-in PG16 HA rehearsal. Only fresh private Unix-socket clusters, never a DSN."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import time

if __package__:
    from .local_cache import postgres_temp_parent
else:
    from local_cache import postgres_temp_parent

BIN = Path("/opt/homebrew/opt/postgresql@16/bin")
USER = "mrr_ha_synthetic"
ENV = {"PATH": "/usr/bin:/bin", "LC_ALL": "C", "PGCONNECT_TIMEOUT": "2"}
ROOT = None
NODES = []


def new_lab(prefix):
    return Path(tempfile.mkdtemp(prefix=prefix, dir=postgres_temp_parent())).resolve()


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def run(tool, *args, expected=0):
    result = subprocess.run(
        [str(BIN / tool), *map(str, args)], env=ENV, text=True,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60,
    )
    require(result.returncode == expected,
            f"{tool}: expected {expected}, got {result.returncode}: {result.stderr}")
    return result.stdout.strip(), result.stderr.strip()


def wait_for(predicate, label):
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.1)
    raise RuntimeError(f"timeout: {label}")


class Node:
    def __init__(self, name, port):
        self.data = ROOT / name
        self.socket = ROOT / (name + "-sock")
        self.socket.mkdir(mode=0o700)
        self.log = ROOT / (name + ".log")
        self.port = port
        NODES.append(self)

    def ctl(self, *args, expected=0):
        return run("pg_ctl", "-D", self.data, *args, expected=expected)

    def start(self):
        # Overrides cloned config too; absolutely no TCP listener.
        opts = f"-p {self.port} -k {self.socket} -c listen_addresses='' -c unix_socket_permissions=0700 -c wal_level=replica -c max_wal_senders=4 -c wal_keep_size=64MB"
        self.ctl("-l", self.log, "-o", opts, "-w", "-t", "30", "start")
        require(self.sql("show data_directory") == str(self.data.resolve()), "wrong cluster")
        require(self.sql("show listen_addresses") == "", "TCP must be disabled")

    def sql(self, statement, expected=0):
        out, err = run("psql", "-X", "-w", "-h", self.socket, "-p", self.port,
                       "-U", USER, "-d", "postgres", "-At", "-v", "ON_ERROR_STOP=1",
                       "-v", "VERBOSITY=verbose", "-c", statement, expected=expected)
        return out if expected == 0 else err

    def fenced(self):
        # Unknown status is not a fence. Only actual pg_ctl stopped + no PID file.
        result = subprocess.run([str(BIN / "pg_ctl"), "-D", str(self.data), "status"],
                                env=ENV, capture_output=True, timeout=10)
        return result.returncode == 3 and not (self.data / "postmaster.pid").exists()

    def stopped(self):
        require(self.fenced(), "stop not verified")
        return True

    def stop(self):
        self.ctl("-w", "-t", "30", "-m", "fast", "stop")
        return self.stopped()

    def clone_from(self, source):
        run("pg_basebackup", "-w", "-h", source.socket, "-p", source.port,
            "-U", USER, "-D", self.data, "-X", "stream", "-R")
        self.start()
        require(self.sql("select pg_is_in_recovery()") == "t", "not standby")

    def caught_up(self, lsn):
        return self.sql(f"select coalesce(pg_last_wal_replay_lsn() >= '{lsn}'::pg_lsn, false)") == "t"


def eligible(fenced, caught_up, in_recovery):
    # Rehearsal policy, NOT a distributed fencing implementation.
    return fenced and caught_up and in_recovery


def try_promote(old, candidate, target):
    if not eligible(old.fenced(), candidate.caught_up(target),
                    candidate.sql("select pg_is_in_recovery()") == "t"):
        return False
    candidate.ctl("-w", "-t", "30", "promote")
    return True


def fingerprint(node):
    return node.sql("select count(*) || ':' || md5(string_agg(id || ':' || payload, ',' order by id)) from ha_synthetic")


def exercise():
    a, b = Node("a", 15431), Node("b", 15432)
    run("initdb", "-D", a.data, "-U", USER, "--auth-local=trust",
        "--auth-host=reject", "--no-locale", "--encoding=UTF8")
    a.start()
    a.sql("create table ha_synthetic(id int primary key, payload text not null)")
    a.sql("insert into ha_synthetic select i, md5(i::text) from generate_series(1,100) i")
    b.clone_from(a)
    baseline = a.sql("select pg_current_wal_flush_lsn()")
    wait_for(lambda: b.caught_up(baseline), "baseline replay")
    require(fingerprint(a) == fingerprint(b), "baseline mismatch")
    require("25006" in b.sql("insert into ha_synthetic values (0,'invalid')", expected=1),
            "standby write not rejected as read-only")
    require(not try_promote(a, b, baseline), "live primary must block promotion")
    require(b.sql("select pg_is_in_recovery()") == "t", "rejected promotion changed role")
    require(not eligible(None, True, True), "unknown fence must block promotion")

    b.sql("select pg_wal_replay_pause()")
    wait_for(lambda: b.sql("select pg_get_wal_replay_pause_state()") == "paused", "pause")
    a.sql("insert into ha_synthetic select i, md5(i::text) from generate_series(101,1100) i")
    target = a.sql("select pg_current_wal_flush_lsn()")
    wait_for(lambda: b.sql(f"select coalesce(pg_last_wal_receive_lsn() >= '{target}'::pg_lsn,false)") == "t",
             "receive target WAL")
    lag = int(b.sql(f"select pg_wal_lsn_diff('{target}',pg_last_wal_replay_lsn())"))
    require(lag > 0 and b.sql("select count(*) from ha_synthetic") == "100", "lag not reproduced")
    expected = fingerprint(a)
    require(expected.startswith("1100:"), "unexpected primary count")
    require(not try_promote(a, b, target), "unfenced lag admitted")
    begin = time.monotonic()
    a.stop()
    require(not try_promote(a, b, target), "lagging promotion admitted")
    require(b.sql("select pg_is_in_recovery()") == "t", "rejected promotion changed role")
    b.sql("select pg_wal_replay_resume()")
    wait_for(lambda: b.caught_up(target), "catch-up after primary stop")
    require(fingerprint(b) == expected, "pre-promotion data mismatch")
    require(try_promote(a, b, target), "promotion denied")
    require(b.sql("select pg_is_in_recovery()") == "f", "promotion failed")
    require(not try_promote(a, b, target), "non-standby must block promotion")
    b.sql("checkpoint")
    timeline = int(b.sql("select timeline_id from pg_control_checkpoint()"))
    require(timeline > 1, "timeline did not advance")
    b.sql("insert into ha_synthetic select i, md5(i::text) from generate_series(1101,1200) i")
    cutover = time.monotonic() - begin
    require("connection" in a.sql("insert into ha_synthetic values (0,'stale')", expected=2).lower(),
            "old endpoint did not fail connection")
    a.stopped()
    # Never restart the old primary. Re-seed a fresh standby on the new timeline.
    c = Node("c", 15433)
    c.clone_from(b)
    b.sql("insert into ha_synthetic select i, md5(i::text) from generate_series(1201,1300) i")
    end = b.sql("select pg_current_wal_flush_lsn()")
    wait_for(lambda: c.caught_up(end), "reseed replay")
    final = fingerprint(b)
    require(final.startswith("1300:") and fingerprint(c) == final, "reseed mismatch")
    require("25006" in c.sql("insert into ha_synthetic values (0,'invalid')", expected=1),
            "reseed standby write not rejected")
    a.stopped()
    print(f"PG_HA promotion=1 policy_reject=5 standby_write_reject=2 old_endpoint_reject=1 "
          f"lag_bytes={lag} delayed_rows=1000 pre_cutover={expected} final={final} "
          f"timeline={timeline} cutover_seconds={cutover:.3f} reseed=1", flush=True)


def main():
    global ROOT
    require(run("postgres", "--version")[0].startswith("postgres (PostgreSQL) 16."),
            "requires PG16")
    ROOT = new_lab("mrr-ha-")
    print(f"private rehearsal: {ROOT}", flush=True)
    try:
        exercise()
    finally:
        # Stop only instances created by this invocation; retain logs on all paths.
        errors = []
        for node in reversed(NODES):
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
        print(f"PG_HA_CLEANUP nodes={len(NODES)} data_dirs=0 socket_entries=0", flush=True)


if __name__ == "__main__":
    main()
