"""Summarize saved GitHub Actions metadata, without contacting or changing GitHub.

Run elapsed time includes queueing and other workflow overhead; job wall times
are not billable minutes. Job snapshots cover only the supplied run attempts.
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from datetime import datetime
import json
from math import ceil
from pathlib import Path


def state(row: dict) -> str:
    status = row['status']
    conclusion = row.get('conclusion')
    if status == 'completed':
        if not isinstance(conclusion, str) or not conclusion:
            raise ValueError('Completed item has no conclusion.')
        return conclusion
    if not isinstance(status, str) or not status or conclusion:
        raise ValueError('Inconsistent workflow status.')
    return status


def seconds(start: str | None, end: str | None) -> int | None:
    if not start or not end:
        return None
    elapsed = (datetime.fromisoformat(end.replace('Z', '+00:00')) -
               datetime.fromisoformat(start.replace('Z', '+00:00'))).total_seconds()
    if elapsed < 0:
        raise ValueError('Completion precedes start.')
    return round(elapsed)


def distribution(values: list[int], missing: int) -> dict:
    ordered = sorted(values)
    return {'count': len(values), 'missing': missing,
            **{f'p{q}': ordered[ceil(len(ordered) * q / 100) - 1] if ordered else None
               for q in (50, 95)}}


def summarize(runs: list[dict], job_snapshots: list[dict] | None = None) -> dict:
    by_id = {}
    groups = defaultdict(list)
    for row in runs:
        number = row['databaseId']
        if number in by_id:
            raise ValueError(f'Duplicate workflow run: {number}.')
        by_id[number] = row
        groups[row['workflowName']].append(row)
    workflows = {}
    for name, group in sorted(groups.items()):
        completed = [row for row in group if row['status'] == 'completed']
        elapsed = [seconds(row.get('createdAt'), row.get('updatedAt')) for row in completed]
        workflows[name] = {'counts': dict(Counter(state(row) for row in group)),
                           'completed_elapsed_seconds': distribution([x for x in elapsed if x is not None], elapsed.count(None))}
    samples = []
    seen = set()
    for snapshot in job_snapshots or []:
        number, attempt = snapshot['databaseId'], snapshot['attempt']
        if number not in by_id or type(attempt) is not int or attempt < 1 or (number, attempt) in seen:
            raise ValueError('Job sample must reference a unique run/attempt in the input.')
        seen.add((number, attempt))
        jobs = snapshot['jobs']
        if len({job['databaseId'] for job in jobs}) != len(jobs):
            raise ValueError('Duplicate job ID in run attempt.')
        actual = [job for job in jobs if job['status'] == 'completed' and state(job) != 'skipped']
        elapsed = [seconds(job.get('startedAt'), job.get('completedAt')) for job in actual]
        samples.append({'run_id': number, 'attempt': attempt, 'workflow': by_id[number]['workflowName'],
                        'counts': dict(Counter(state(job) for job in jobs)),
                        'completed_job_seconds': sum(x for x in elapsed if x is not None),
                        'timed_jobs': len(elapsed) - elapsed.count(None), 'missing_job_times': elapsed.count(None),
                        'failed_jobs': [job['name'] for job in jobs if state(job) in ('failure', 'timed_out', 'startup_failure')]})
    dates = [row['createdAt'] for row in runs if row.get('createdAt')]
    return {'run_count': len(runs), 'counts': dict(Counter(state(row) for row in runs)),
            'created_window': {'from': min(dates, default=None), 'to': max(dates, default=None)},
            'workflows': workflows, 'job_samples': samples}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runs', type=Path, required=True, help='gh run list JSON')
    parser.add_argument('--jobs', type=Path, action='append', default=[], help='Optional gh run view JSON (repeatable)')
    args = parser.parse_args()
    runs = json.loads(args.runs.read_text(encoding='utf-8'))
    jobs = [json.loads(path.read_text(encoding='utf-8')) for path in args.jobs]
    print(json.dumps(summarize(runs, jobs), indent=2, ensure_ascii=False))


if __name__ == '__main__':
    main()
