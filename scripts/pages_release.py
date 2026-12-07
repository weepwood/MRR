"""Resolve the latest published stable release and verify the public demo identity."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import time
from urllib.error import URLError
from urllib.request import Request, urlopen

from scripts.release_candidate import gh_json, tag_commit


SHA_RE = re.compile(r'[0-9a-f]{40}')
TAG_RE = re.compile(r'v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)')


def resolve_release(repo: str, expected_sha: str = '') -> tuple[str, str]:
    release = gh_json(f'repos/{repo}/releases/latest')
    tag = release.get('tag_name', '')
    if (release.get('draft') is not False or release.get('prerelease') is not False
            or not release.get('published_at') or not TAG_RE.fullmatch(tag)):
        raise ValueError('Pages requires a published stable version tag.')
    version = tag[1:]
    sha = tag_commit(repo, version)
    if not sha or not SHA_RE.fullmatch(sha) or (expected_sha and sha != expected_sha):
        raise ValueError('Pages source is not the latest published release commit.')
    return version, sha


def verify_identity(data: dict, version: str, sha: str) -> None:
    if not isinstance(data, dict) or data != {'version': version, 'source_sha': sha, 'mode': 'mock'}:
        raise ValueError('Public Pages identity does not match the published release.')


def verify_public(url: str, version: str, sha: str) -> None:
    if not url.startswith('https://'):
        raise ValueError('Pages verification requires an HTTPS deployment URL.')
    for attempt in range(12):
        try:
            request = Request(f'{url.rstrip("/")}/build-info.json?sha={sha}&attempt={attempt}',
                              headers={'Cache-Control': 'no-cache', 'Accept': 'application/json'})
            with urlopen(request, timeout=15) as response:
                verify_identity(json.load(response), version, sha)
            print(f'Public Pages verified: v{version} {sha}')
            return
        except (URLError, TimeoutError, ValueError):
            if attempt == 11:
                raise
            time.sleep(10)


def main() -> None:
    parser = argparse.ArgumentParser(__doc__)
    parser.add_argument('command', choices=('resolve', 'verify'))
    parser.add_argument('--repo', default=os.environ.get('GITHUB_REPOSITORY', ''))
    parser.add_argument('--sha', default='')
    parser.add_argument('--version', default='')
    parser.add_argument('--output', type=Path)
    parser.add_argument('--url', default='')
    args = parser.parse_args()
    if args.command == 'resolve':
        version, sha = resolve_release(args.repo, args.sha)
        if args.output:
            with args.output.open('a', encoding='utf-8') as output:
                output.write(f'version={version}\nsource_sha={sha}\n')
        print(f'Published Pages source: v{version} {sha}')
    else:
        if not TAG_RE.fullmatch('v' + args.version) or not SHA_RE.fullmatch(args.sha):
            raise ValueError('Exact release version and commit are required.')
        verify_public(args.url, args.version, args.sha)


if __name__ == '__main__':
    main()
