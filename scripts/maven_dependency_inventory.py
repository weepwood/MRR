"""Generate a CycloneDX inventory from Maven's resolved dependency tree and verify OSV coverage."""
from __future__ import annotations

import argparse
import json
from pathlib import Path


def inventory(tree: dict) -> dict:
    packages: dict[str, dict] = {}
    def visit(node: dict) -> None:
        for child in node.get('children', []):
            group, name, version = (child[key] for key in ('groupId', 'artifactId', 'version'))
            if not all(isinstance(value, str) and value for value in (group, name, version)):
                raise ValueError('Invalid Maven coordinate')
            if any('${' in value for value in (group, name, version)):
                raise ValueError('Unresolved Maven coordinate')
            purl = f'pkg:maven/{group}/{name}@{version}'
            packages[purl] = {'type': 'library', 'group': group, 'name': name,
                              'version': version, 'purl': purl}
            visit(child)
    visit(tree)
    if not packages:
        raise ValueError('Empty Maven dependency inventory')
    return {'bomFormat': 'CycloneDX', 'specVersion': '1.5', 'version': 1,
            'components': [packages[key] for key in sorted(packages)]}


def verify(bom: dict, report: dict) -> int:
    expected = {component['purl'] for component in bom['components']}
    if not expected:
        raise ValueError('Empty dependency inventory')
    scanned = set()
    vulnerabilities = []
    for result in report['results']:
        for item in result['packages']:
            package = item['package']
            if package['ecosystem'] != 'Maven':
                raise ValueError('Unexpected ecosystem in Maven scan')
            scanned.add(package['purl'])
            vulnerabilities.extend((package['purl'], finding['id'])
                                   for finding in item.get('vulnerabilities', []))
    if scanned != expected:
        raise ValueError(f'Incomplete scan: {len(expected - scanned)} missing, {len(scanned - expected)} unexpected')
    if vulnerabilities:
        raise ValueError('Maven advisories: ' + ', '.join(f'{purl} {advisory}' for purl, advisory in vulnerabilities))
    return len(scanned)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    create = sub.add_parser('create')
    create.add_argument('tree', type=Path)
    create.add_argument('bom', type=Path)
    check = sub.add_parser('verify')
    check.add_argument('bom', type=Path)
    check.add_argument('report', type=Path)
    args = parser.parse_args()
    if args.command == 'create':
        bom = inventory(json.loads(args.tree.read_text()))
        args.bom.write_text(json.dumps(bom, indent=2) + '\n')
        print(f"Inventoried {len(bom['components'])} Maven dependencies")
    else:
        count = verify(json.loads(args.bom.read_text()), json.loads(args.report.read_text()))
        print(f'All {count} resolved Maven packages scanned; no reported advisories')


if __name__ == '__main__':
    main()
