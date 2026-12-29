"""在同一获批固定副本上按源行复核扫描、统计、装箱关联，仅输出汇总。"""
import argparse
import json
from pathlib import Path
import re
import subprocess

from scan_repair_reconciliation import digest, lock_checkpoint, require, save

SQL = Path(__file__).with_name("archive-consistency.sql")
SOURCES = ("scan", "statistics", "box")
LINKS = ("UNLINKED", "ORPHAN", "LINKED_MATCH", "LINKED_WRONG_TARGET",
         "LINKED_CODE_CONFLICT", "LINKED_UNVERIFIED")
REASONS = ("NO_MATCH", "AMBIGUOUS", "CODE_CONFLICT", "SHELF_ONLY_CANDIDATE",
           "UNIQUE_MATCH", "INVALID_CODE", "IDENTITY_INSUFFICIENT")


def counters():
    return {"rows": 0, "links": dict.fromkeys(LINKS, 0), "reasons": dict.fromkeys(REASONS, 0),
            "unlinkedReasons": dict.fromkeys(REASONS, 0)}


def read(args):
    path = args.checkpoint
    if not args.resume:
        require(not path.exists(), "检查点已存在，请明确续跑或使用新文件")
        return None
    state = json.loads(path.read_text(encoding="utf-8"))
    require(isinstance(state, dict) and state.pop("checksum", None) == digest(state), "检查点损坏")
    require(state["version"] == 1 and state["snapshot"] == args.snapshot and state["ruleVersion"] == 1,
            "检查点格式、快照标签或规则版本不一致")
    require(not state["complete"], "该检查点已完成")
    return state


def fetch(args, state):
    command = ["psql", "-XwqAt", "-v", "ON_ERROR_STOP=1", "-v", f"batch_size={args.batch_size}"]
    for kind in SOURCES:
        after = state["sources"][kind]["lastId"] if state else None
        command.extend(["-v", f"after_{kind}={after or ''}"])
    result = subprocess.run(command + ["-f", str(SQL)], capture_output=True, timeout=30, check=True)
    return json.loads(result.stdout)


def add(counts, group):
    n, link, reason = group["n"], group["link"], group["reason"]
    counts["rows"] += n
    counts["links"][link] += n
    counts["reasons"][reason] += n
    if link == "UNLINKED":
        counts["unlinkedReasons"][reason] += n


def advance(args, state, page):
    if state is None:
        sources = {kind: dict(counters(), lastId=None) for kind in SOURCES}
        sources["scan"]["activity"] = {key: counters() for key in ("active", "inactive", "unknown")}
        state = dict(version=1, ruleVersion=1, snapshot=args.snapshot, sources=sources,
                     database=page["database"], bounds=page["bounds"])
    require(state["database"] == page["database"] and state["bounds"] == page["bounds"],
            "数据库、表或主键范围变化，请核对固定副本")
    totals = dict.fromkeys(SOURCES, 0)
    for group in page["groups"]:
        kind = group["kind"]
        require(group["rule_version"] == state["ruleVersion"] and group["n"] > 0, "规则版本或分组数量异常")
        totals[kind] += group["n"]
        source = state["sources"][kind]
        add(source, group)
        if kind == "scan":
            add(source["activity"][group["activity"]], group)
    for kind in SOURCES:
        source = state["sources"][kind]
        lo, hi = (state["bounds"][kind][key] for key in ("lo", "hi"))
        progress = page["progress"].get(kind)
        if not progress:
            require(totals[kind] == 0 and source["lastId"] == hi, "在到达上界前遇到空页")
            continue
        last, n = progress["last_id"], progress["n"]
        require(n == totals[kind] and 0 < n <= args.batch_size and (n == args.batch_size or last == hi),
                "分页计数不一致")
        require(int(lo) <= int(last) <= int(hi)
                and (source["lastId"] is None or int(last) > int(source["lastId"])), "源表游标异常")
        source["lastId"] = last
    state["complete"] = all(state["sources"][k]["lastId"] == state["bounds"][k]["hi"] for k in SOURCES)
    return state


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkpoint", type=Path, required=True)
    parser.add_argument("--snapshot", required=True, help="固定副本的非敏感标签")
    parser.add_argument("--batch-size", type=int, default=100)
    parser.add_argument("--max-pages", type=int, default=1)
    parser.add_argument("--resume", action="store_true")
    args = parser.parse_args()
    try:
        require(1 <= args.batch_size <= 1000 and 1 <= args.max_pages <= 1000, "分页参数越界")
        require(re.fullmatch(r"[A-Za-z0-9_.-]{1,64}", args.snapshot), "快照标签格式错误")
        path = args.checkpoint
        require(path.suffix == ".json" and not path.is_symlink(), "请使用独立的 JSON 文件")
        with path.with_suffix(".json.lock").open("a+b") as lock:
            lock_checkpoint(lock)
            state = read(args)
            for _ in range(args.max_pages):
                state = advance(args, state, fetch(args, state))
                save(path, state)
                if state["complete"]:
                    break
        print(json.dumps(state, sort_keys=True))
    except (OSError, subprocess.SubprocessError, UnicodeError, json.JSONDecodeError, KeyError, TypeError):
        parser.exit(1, "读取或保存失败，请核对只读连接、规则版本和检查点。\n")
    except ValueError as exc:
        parser.exit(1, f"{exc}。\n")


if __name__ == "__main__":
    main()
