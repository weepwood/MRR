#!/usr/bin/env python3
"""Opt-in PG16 crash/failover rehearsal; not a production failover controller."""
import signal
import subprocess
import tempfile
import threading
import time
from pathlib import Path

import local_postgres_ha_rehearsal as ha
from local_postgres_ha_rehearsal import Node, require, run, wait_for, fingerprint

# Deliberately small synthetic loss budget; not a hospital RPO decision.
LOSS_BUDGET = 1024 * 1024


def processes():
    out = subprocess.check_output(["/bin/ps", "-axo", "pid=,ppid=,stat="], text=True)
    return {int(p): (int(parent), state) for p, parent, state in
            (line.split() for line in out.splitlines())}


class Primary(Node):
    def start(self):
        with self.log.open("wb") as log:
            self.proc = subprocess.Popen(
                [str(ha.BIN / "postgres"), "-D", str(self.data), "-p", str(self.port),
                 "-k", str(self.socket), "-c", "listen_addresses=",
                 "-c", "unix_socket_permissions=0700", "-c", "wal_level=replica",
                 "-c", "max_wal_senders=4", "-c", "wal_keep_size=64MB"],
                env=ha.ENV, stdout=log, stderr=subprocess.STDOUT)
        self.children = set()
        wait_for(lambda: self.ready(), "primary startup")
        require(self.sql("show data_directory") == str(self.data.resolve()), "wrong cluster")
        require(self.sql("show listen_addresses") == "", "TCP enabled")
        require(int((self.data / "postmaster.pid").read_text().splitlines()[0])
                == self.proc.pid, "not owned postmaster")

    def ready(self):
        return subprocess.run(
            [str(ha.BIN / "pg_isready"), "-h", str(self.socket), "-p", str(self.port),
             "-U", ha.USER, "-d", "postgres", "-q"], env=ha.ENV,
            timeout=4).returncode == 0

    def crash(self):
        require(self.proc.poll() is None, "primary already exited")
        require(int((self.data / "postmaster.pid").read_text().splitlines()[0])
                == self.proc.pid, "PID changed")
        self.children = {p for p, (parent, _) in processes().items()
                         if parent == self.proc.pid}
        require(self.children, "no postgres children observed")
        self.proc.send_signal(signal.SIGKILL)

    def crash_fence(self):
        if self.proc.poll() != -signal.SIGKILL:
            return False
        live = processes()
        if any(p in live and not live[p][1].startswith("Z") for p in self.children):
            return False
        # No restart of the killed node; remove only stale markers in its private root.
        if self.ready():
            return False
        status = subprocess.run([str(ha.BIN / "pg_ctl"), "-D", str(self.data), "status"],
                                env=ha.ENV, capture_output=True, timeout=4)
        if status.returncode != 3:
            return False
        for path in (self.data / "postmaster.pid",
                     self.socket / f".s.PGSQL.{self.port}",
                     self.socket / f".s.PGSQL.{self.port}.lock"):
            path.unlink(missing_ok=True)
        return self.fenced()


def lsn_int(lsn):
    hi, lo = lsn.split("/")
    return (int(hi, 16) << 32) + int(lo, 16)


def promote_with_budget(old, standby, received, gap, budget):
    if not (old.fenced() and standby.caught_up(received)
            and standby.sql("select pg_is_in_recovery()") == "t"
            and 0 <= gap <= budget):
        return False
    standby.ctl("-w", "-t", "30", "promote")
    return True


def supervise(old, standby, last_ack, permit_loss, result):
    try:
        # Supervisor runs before crash; never treats a failed connection alone as fencing.
        require(not old.crash_fence(), "live primary erroneously fenced")
        result["live_reject"] = 1
        result["ready"].set()
        wait_for(lambda: old.proc.poll() is not None, "crash detection")
        result["detected"] = time.monotonic()
        wait_for(old.crash_fence, "owned crash fence")
        result["fenced"] = time.monotonic()
        require(standby.sql("select pg_is_in_recovery()") == "t", "not standby")
        received = standby.sql("select pg_last_wal_receive_lsn()")
        require(received, "unknown receive LSN")
        wait_for(lambda: standby.caught_up(received), "received WAL replay")
        gap = max(0, lsn_int(last_ack) - lsn_int(received))
        result["wal_gap"] = gap
        promoted = promote_with_budget(old, standby, received, gap, 0)
        result["strict_reject"] = int(not promoted)
        if not promoted:
            require(gap > 0 and standby.sql("select pg_is_in_recovery()") == "t",
                    "unexpected strict rejection or role change")
            require(not promote_with_budget(old, standby, received, gap, gap - 1),
                    "over-budget promotion admitted")
            result["budget_reject"] = 1
            require(permit_loss and promote_with_budget(old, standby, received, gap, LOSS_BUDGET),
                    "loss policy rejected promotion")
        require(standby.sql("select pg_is_in_recovery()") == "f", "not promoted")
        result["before"] = fingerprint(standby)
        standby.sql("insert into ha_synthetic values (10001,'post-failover')")
        result["writable"] = time.monotonic()
        standby.sql("checkpoint")
        require(standby.sql("select timeline_id from pg_control_checkpoint()") == "2",
                "unexpected timeline")
    except Exception as exc:
        result["error"] = exc
    finally:
        result["ready"].set()


def scenario(name, permit_loss):
    a, b = Primary(name + "-a", 15441), Node(name + "-b", 15442)
    run("initdb", "-D", a.data, "-U", ha.USER, "--auth-local=trust",
        "--auth-host=reject", "--no-locale", "--encoding=UTF8")
    a.start()
    a.sql("create table ha_synthetic(id int primary key, payload text not null)")
    require(a.sql("show synchronous_commit") == "on", "local flush required")
    a.sql("insert into ha_synthetic select i, md5(i::text) from generate_series(1,100) i")
    b.clone_from(a)
    a.sql("update ha_synthetic set payload=payload where id=100")
    baseline_ack = time.monotonic()
    baseline = a.sql("select pg_current_wal_flush_lsn()")
    wait_for(lambda: b.caught_up(baseline), "baseline replay")
    expected_baseline = fingerprint(a)
    require(fingerprint(b) == expected_baseline, "baseline mismatch")
    if permit_loss:
        # Real WAL transport disconnect, not merely paused replay.
        b.sql("alter system set primary_conninfo = ''")
        b.sql("select pg_reload_conf()")
        wait_for(lambda: b.sql("select count(*) from pg_stat_wal_receiver") == "0",
                 "receiver disconnect")
        require(b.sql("show primary_conninfo") == "", "receiver may reconnect")
    # Last known retained commit just before fault injection, excluding clone setup.
    retained_ack = baseline_ack
    ack = retained_ack
    for batch in range(10):
        first = 101 + batch * 10
        a.sql(f"insert into ha_synthetic select i, md5(i::text) from generate_series({first},{first+9}) i")
        ack = time.monotonic()
        time.sleep(0.04)
    last_ack = a.sql("select pg_current_wal_flush_lsn()")
    expected_full = fingerprint(a)
    require(expected_full.startswith("200:"), "missing acknowledged rows")
    if not permit_loss:
        wait_for(lambda: b.caught_up(last_ack), "zero-loss replay")
        retained_ack = ack
    else:
        require(fingerprint(b) == expected_baseline, "fault did not isolate WAL")
    result = {"ready": threading.Event()}
    thread = threading.Thread(target=supervise, args=(a,b,last_ack,permit_loss,result))
    thread.start()
    try:
        require(result["ready"].wait(5), "supervisor startup timeout")
        require("error" not in result, str(result.get("error")))
        crash_at = time.monotonic()
        a.crash()
    finally:
        thread.join(timeout=100)
    require(not thread.is_alive(), "supervisor still running")
    require("error" not in result, str(result.get("error")))
    expected = expected_baseline if permit_loss else expected_full
    require(result["strict_reject"] == int(permit_loss)
            and result.get("budget_reject", 0) == int(permit_loss), "policy mismatch")
    require(result["before"] == expected, "recovered content mismatch")
    require(b.sql("select count(*) from ha_synthetic where id between 101 and 200")
            == ("0" if permit_loss else "100"), "loss count mismatch")
    require(b.sql("select payload from ha_synthetic where id=10001") == "post-failover",
            "new primary write not durable-visible")
    require(a.fenced(), "old primary no longer fenced")
    a.sql("select 1", expected=2)
    print(f"PG_FAILOVER mode={name} kills=1 promotions=1 live_reject={result['live_reject']} "
          f"strict_reject={result['strict_reject']} budget_reject={result.get('budget_reject', 0)} "
          f"acked=200 retained={100 if permit_loss else 200} "
          f"lost_rows={100 if permit_loss else 0} lost_tx={10 if permit_loss else 0} "
          f"wal_gap_bytes={result['wal_gap']} ack_span_s={ack-retained_ack:.3f} "
          f"retained_age_s={crash_at-retained_ack:.3f} "
          f"detect_s={result['detected']-crash_at:.3f} "
          f"fence_s={result['fenced']-crash_at:.3f} "
          f"rto_s={result['writable']-crash_at:.3f} digest={result['before']} "
          "timeline=2 old_endpoint_reject=1", flush=True)
    b.stop()


def main():
    require(run("postgres", "--version")[0].startswith("postgres (PostgreSQL) 16."),
            "requires PG16")
    ha.ROOT = Path(tempfile.mkdtemp(prefix="mrr-ha-crash-", dir="/tmp")).resolve()
    print(f"private rehearsal: {ha.ROOT}", flush=True)
    try:
        scenario("caught-up", False)
        scenario("transport-loss", True)
    finally:
        # Never erase data for an unverified crashed instance.
        import shutil
        for node in reversed(ha.NODES):
            if isinstance(node, Primary) and hasattr(node, "proc"):
                if node.proc.poll() == -signal.SIGKILL:
                    require(node.crash_fence(), "crashed instance not fenced")
                elif node.proc.poll() is None:
                    node.stop()
                    node.proc.wait(timeout=10)
            elif (node.data / "postmaster.pid").exists():
                node.stop()
            if node.data.exists():
                if (node.data / "PG_VERSION").exists():
                    node.stopped()
                require(not any(node.socket.iterdir()), "socket residue")
                shutil.rmtree(node.data)
            require(not any(node.socket.iterdir()), "socket residue")
        print(f"PG_FAILOVER_CLEANUP nodes={len(ha.NODES)} data_dirs=0 socket_entries=0", flush=True)


if __name__ == "__main__":
    main()
