"""Bounded read-only reconciliation of a completed census on one frozen copy."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

SQL = Path(__file__).with_name("scan-repair-reconciliation.sql")
START = -2147483649
IDENTITY = ("jobId", "jobCreated", "revision", "upperId", "anomalyCount")
COUNTS = ("issues", "unlinkedAtCensus", "missingScan", "linkMismatch",
          "eventMismatch", "historyMismatch", "linkedWithoutOrder")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(state):
    return hashlib.sha256(json.dumps(state, sort_keys=True).encode()).hexdigest()


def lock_checkpoint(f):
    # Keep the sidecar in place: replacing the JSON file changes its inode.
    try:
        if os.name == "nt":
            import msvcrt
            if not f.tell():
                f.write(b"0")
                f.flush()
            f.seek(0)
            msvcrt.locking(f.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(f.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        raise ValueError("检查点已被占用或不支持文件锁") from None


def read_checkpoint(args):
    path = args.checkpoint
    if not args.resume:
        require(not path.exists(), "检查点已存在，请明确续跑或使用新文件")
        return None
    state = json.loads(path.read_text(encoding="utf-8"))
    require(isinstance(state, dict) and state.pop("checksum", None) == digest(state),
            "检查点损坏，请从固定副本重新核对")
    require(state["version"] == 1 and state["snapshot"] == args.snapshot
            and state["jobId"] == str(args.job_id), "快照标签、任务或格式不一致")
    require(not state["complete"], "该检查点已完成")
    return state


def save(path, state):
    # Publish cursor and counters together, only after psql has committed successfully.
    f = tempfile.NamedTemporaryFile(dir=path.parent, delete=False, mode="w", encoding="utf-8")
    tmp = Path(f.name)
    try:
        with f:
            json.dump(dict(state, checksum=digest(state)), f, sort_keys=True)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    finally:
        tmp.unlink(missing_ok=True)


def fetch(args, after):
    result = subprocess.run(
        ["psql", "-XwqAt", "-v", f"job_id={args.job_id}", "-v", f"after_id={after}",
         "-v", f"batch_size={args.batch_size}", "-f", str(SQL)],
        capture_output=True, timeout=35, check=True)
    return json.loads(result.stdout)


def advance(args, state, page, after):
    if state is None:
        state = {key: page[key] for key in IDENTITY}
        state.update(version=1, snapshot=args.snapshot, states={}, **dict.fromkeys(COUNTS, 0))
    require(page["jobId"] == str(args.job_id) and all(page[k] == state[k] for k in IDENTITY),
            "任务时间、版本、范围或异常总数已变化")
    n, last = page["issues"], page["lastId"]
    require(0 <= n <= args.batch_size and last <= state["upperId"]
            and (last > after if n else last == after), "分页游标异常")
    unlinked = page["unlinkedAtCensus"]
    require(0 <= unlinked <= n and sum(page["states"].values()) == unlinked
            and all(0 <= page[k] <= unlinked for k in COUNTS[2:]), "分页计数不一致")
    for key in COUNTS:
        state[key] += page[key]
    for status, count in page["states"].items():
        state["states"][status] = state["states"].get(status, 0) + count
    require(state["issues"] <= state["anomalyCount"]
            and (n or state["issues"] == state["anomalyCount"]), "累计明细与普查异常总数不一致")
    state.update(lastId=last, complete=n == 0)
    return state


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkpoint", type=Path, required=True)
    parser.add_argument("--snapshot", required=True, help="固定副本的非敏感标签")
    parser.add_argument("--job-id", required=True, type=int)
    parser.add_argument("--batch-size", type=int, default=100)
    parser.add_argument("--max-pages", type=int, default=1)
    parser.add_argument("--resume", action="store_true")
    args = parser.parse_args()
    try:
        require(0 < args.job_id < 2**63 and 1 <= args.batch_size <= 1000
                and 1 <= args.max_pages <= 1000, "任务号或批次参数越界")
        require(re.fullmatch(r"[A-Za-z0-9_.-]{1,64}", args.snapshot), "快照标签格式错误")
        path = args.checkpoint
        require(path.suffix == ".json" and not path.is_symlink(), "请使用独立的 JSON 文件")
        with path.with_suffix(".json.lock").open("a+b") as lock:
            lock_checkpoint(lock)
            state = read_checkpoint(args)
            for _ in range(args.max_pages):
                after = START if state is None else state["lastId"]
                state = advance(args, state, fetch(args, after), after)
                save(args.checkpoint, state)
                if state["complete"]:
                    break
        print(json.dumps(state, sort_keys=True))
    except (OSError, subprocess.SubprocessError, json.JSONDecodeError, UnicodeError, KeyError, TypeError, AttributeError):
        parser.exit(1, "读取或保存失败，请核对只读连接、任务状态和检查点文件。\n")
    except ValueError as exc:
        parser.exit(1, f"{exc}。\n")


if __name__ == "__main__":
    main()
