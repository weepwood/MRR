"""Check the selected Playwright shard against the actual JSON report."""
import argparse
import json
from pathlib import Path


SHARDS = 8


def entries(report):
    pending = list(report['suites'])
    while pending:
        suite = pending.pop()
        pending.extend(suite.get('suites', []))
        for spec in suite.get('specs', []):
            for test in spec['tests']:
                yield spec, test


def slowest(report, limit=5):
    # Include the cost of retries. Never copy titles, error text or payloads into the summary.
    rows = [(sum(attempt['duration'] for attempt in test['results']),
             spec['file'], spec['line'], len(test['results']))
            for spec, test in entries(report) if test['projectName'] == 'chromium']
    return sorted(rows, reverse=True)[:limit]


def cases(report, shard, *, executed):
    if not 1 <= shard <= SHARDS:
        raise ValueError('Shard outside the required matrix.')
    if report.get('errors') or report['config']['shard'] != {'current': shard, 'total': SHARDS}:
        raise ValueError('Invalid shard identity or Playwright setup error.')
    found = {}
    for spec, test in entries(report):
        key = (test['projectName'], spec['id'])
        if key in found or key[0] not in ('warmup', 'chromium'):
            raise ValueError(f'Duplicate or unexpected browser test: {key}')
        if executed and (
            test['status'] not in ('expected', 'flaky')
            or not test['results'] or test['results'][-1]['status'] != 'passed'
        ):
            raise ValueError(f'Incomplete browser test: {key}')
        found[key] = test['status']
    if {project for project, _ in found} != {'warmup', 'chromium'}:
        raise ValueError('Both warmup and Chromium tests are required.')
    return found


def verify(plan, actual, shard):
    expected = cases(plan, shard, executed=False)
    observed = cases(actual, shard, executed=True)
    if expected.keys() != observed.keys():
        raise ValueError(f'Unexpected test set: {sorted(expected.keys() ^ observed.keys())[:5]}')
    return sum(project == 'chromium' for project, _ in observed), list(observed.values()).count('flaky')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('shard', type=int, choices=range(1, SHARDS + 1))
    parser.add_argument('plan', type=Path)
    parser.add_argument('actual', type=Path)
    args = parser.parse_args()
    actual = json.loads(args.actual.read_text())
    count, flaky = verify(json.loads(args.plan.read_text()), actual, args.shard)
    print(f'Chromium {args.shard}/{SHARDS}: {count} cases plus warmup, {flaky} flaky results.')
    for ms, file, line, attempts in slowest(actual):
        print(f'- `{file}:{line}` {ms / 1000:.1f}s ({attempts} attempts)')
