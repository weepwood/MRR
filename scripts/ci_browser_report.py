"""Check the selected Playwright shard against the actual JSON report."""
import argparse
import json
from pathlib import Path


def cases(report, shard, *, executed):
    if report.get('errors') or report['config']['shard'] != {'current': shard, 'total': 3}:
        raise ValueError('Invalid shard identity or Playwright setup error.')
    found = {}
    pending = list(report['suites'])
    while pending:
        suite = pending.pop()
        pending.extend(suite.get('suites', []))
        for spec in suite.get('specs', []):
            for test in spec['tests']:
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
    parser.add_argument('shard', type=int, choices=(1, 2, 3))
    parser.add_argument('plan', type=Path)
    parser.add_argument('actual', type=Path)
    args = parser.parse_args()
    count, flaky = verify(json.loads(args.plan.read_text()), json.loads(args.actual.read_text()), args.shard)
    print(f'Chromium {args.shard}/3: {count} cases plus warmup, {flaky} flaky results.')
