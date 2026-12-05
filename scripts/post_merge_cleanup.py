#!/usr/bin/env python3
"""Audit and safely retire a merged PR's source branch. Dry-run by default."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def git(*args):
    return run("git", *args)


def ancestor(sha, ref):
    return subprocess.run(
        ["git", "merge-base", "--is-ancestor", sha, ref],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    ).returncode == 0


def worktrees():
    return [
        dict(line.split(" ", 1) if " " in line else (line, "")
             for line in block.splitlines())
        for block in git("worktree", "list", "--porcelain").split("\n\n")
    ]


def source_blocker(pr, active, default):
    branch = pr["headRefName"]
    if pr["state"] != "MERGED" or not pr.get("mergeCommit"):
        return "PR 未合并"
    if pr["isCrossRepository"] or pr["baseRefName"] != default:
        return "跨仓库或非正式主线 PR，需单独核验"
    if branch == default or branch.startswith(("integration/", "release/")):
        return "保护分支"
    if branch in active:
        return "仍被开放 PR 使用"
    return None


def ref_blocker(current, expected):
    return "分支 SHA 与已合并 PR 不一致" if current and current != expected else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pr", type=int)
    parser.add_argument("--apply", action="store_true", help="执行已验证的回收")
    parser.add_argument("--idle-worktree", type=Path, help="确认此专属 worktree 已停止使用；必须与实际路径一致")
    args = parser.parse_args()
    # MRR is the intended repository; never let gh choose a different fork.
    repo = "weepwood/MRR"
    origin = git("remote", "get-url", "origin").rstrip("/")
    if origin not in ("https://github.com/weepwood/MRR", "https://github.com/weepwood/MRR.git",
                      "git@github.com:weepwood/MRR.git", "ssh://git@github.com/weepwood/MRR.git"):
        raise ValueError("origin 不是 MRR")
    if git("rev-parse", "--is-shallow-repository") != "false":
        raise ValueError("浅克隆：不能可靠验证历史")
    git("fetch", "origin", "--prune")
    def snapshot():
        pr = json.loads(run("gh", "pr", "view", str(args.pr), "-R", repo, "--json",
                            "state,headRefName,headRefOid,baseRefName,mergeCommit,isCrossRepository"))
        opened = json.loads(run("gh", "pr", "list", "-R", repo, "--state", "open", "--limit",
                                "1000", "--json", "headRefName,baseRefName"))
        if len(opened) >= 1000:
            raise ValueError("开放 PR 列表可能不完整")
        active = {p[k] for p in opened for k in ("headRefName", "baseRefName")}
        return pr, active

    pr, active = snapshot()
    reason = source_blocker(pr, active, "main")
    if reason:
        raise ValueError(reason)
    if not ancestor(pr["mergeCommit"]["oid"], "origin/main"):
        raise ValueError("合并提交未进入当前 origin/main")
    branch, sha = pr["headRefName"], pr["headRefOid"]
    ref = "refs/heads/" + branch
    local = git("for-each-ref", "--format=%(objectname)", ref)
    if "\n" in local:
        raise ValueError("引用不唯一")
    remote_line = git("ls-remote", "--heads", "origin", ref)
    remote = remote_line.split("\t")[0] if remote_line else ""
    wt = next((w for w in worktrees() if w.get("branch") == ref), None)
    blockers = [f"{side}: {reason}" for side, current in (("local", local), ("remote", remote))
                if (reason := ref_blocker(current, sha))]
    path = Path(wt["worktree"]).resolve() if wt else None

    def check_worktree():
        if not path:
            return []
        if "locked" in wt or "prunable" in wt or not path.is_dir():
            return ["worktree 已锁定或路径失效"]
        if Path.cwd().resolve().is_relative_to(path):
            return ["不能删除当前工作目录"]
        if git("-C", str(path), "rev-parse", "HEAD") != sha:
            return ["worktree HEAD 已变化"]
        # Including ignored files avoids loss of private configuration, logs and artifacts.
        if git("-C", str(path), "status", "--porcelain=v1", "--ignored=matching"):
            return ["worktree 有修改、未跟踪或忽略文件；先人工确认并归档"]
        if not args.idle_worktree or args.idle_worktree.resolve() != path:
            return ["需确认专属 worktree 已停止使用（--idle-worktree）"]
        return []

    blockers.extend(check_worktree())
    print(json.dumps({"pr": args.pr, "branch": branch, "head": sha, "local": bool(local),
                      "remote": bool(remote), "worktree": str(path) if path else None,
                      "blockers": blockers, "mode": "apply" if args.apply else "plan"},
                     ensure_ascii=False, indent=2), flush=True)
    if blockers:
        return 2
    if not args.apply:
        return 0
    # Recheck PR metadata and active users immediately before mutations.
    if snapshot() != (pr, active):
        raise ValueError("PR 状态已变化，请重新审查")
    if check_worktree():
        raise ValueError("worktree 状态已变化")
    if local:
        backup = f"refs/mrr-cleanup-archive/pr-{args.pr}/{branch}"
        # Preserve an exact local recovery point, including squash-only history.
        git("update-ref", backup, sha)
        if path:
            git("worktree", "remove", str(path))
        if any(w.get("branch") == ref for w in worktrees()):
            raise ValueError("分支仍被 worktree 使用")
        git("update-ref", "-d", ref, sha)
        print(f"本地已删除 {branch}；恢复引用 {backup}")
    if remote:
        # Compare-and-delete: a concurrent push must never be overwritten.
        git("push", f"--force-with-lease={ref}:{sha}", "origin", ":" + ref)
        print(f"远程已删除 {branch}")
    git("fetch", "origin", "--prune")
    if git("for-each-ref", "--format=%(objectname)", ref) or git("ls-remote", "--heads", "origin", ref):
        raise ValueError("回收后引用仍存在；请复查")
    print("回收完成；请快进干净的 main 并记录结果。")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        print(f"停止：{exc}", file=sys.stderr)
        sys.exit(2)
