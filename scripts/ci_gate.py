"""Select PR/main checks and fail closed when a selected job did not succeed."""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import subprocess

from scripts.backend_test_scope import classify_paths as backend_scope
from scripts.backend_test_scope import requires_real_checks
from scripts.ci_build_scope import needs_release_build
from scripts.ci_targeted_e2e import select_plan
from scripts.frontend_test_scope import classify_paths as frontend_scope

JOBS = ('frontend', 'backend', 'integration', 'windows', 'recovery', 'release', 'development', 'e2e', 'docs', 'security')
PAGES_DEMO_SMOKE_WORKFLOW = '.github/workflows/deploy-pages-demo.yml'
# Narrow allowlist: a business view's index.vue can contain permissions,
# patient identifiers, export or migration logic despite its harmless filename.
FRONTEND_ROOT = 'frontend-fantastic-admin/'
PRESENTATION_PREFIXES = tuple(
    FRONTEND_ROOT + 'src/' + area + '/'
    for area in (
        'views/help', 'views/ui-components',
        'components/AppEmpty', 'components/AppLoading', 'components/MrrMetricCard',
        'components/MrrPageHeader', 'components/MrrPageShell', 'components/MrrSectionCard',
        'components/MrrStatusTag', 'ui/components/FaCard', 'ui/components/FaDivider',
        'ui/components/FaKbd', 'ui/components/FaProgress', 'ui/components/FaCopyright',
    )
)
STYLE_SUFFIXES = ('.css', '.scss', '.sass', '.less', '.pcss')


def is_presentation_path(path: str) -> bool:
    return (
        path.startswith(FRONTEND_ROOT + 'src/assets/styles/') and path.lower().endswith(STYLE_SUFFIXES)
        or path.startswith(PRESENTATION_PREFIXES)
    )
DEVELOPMENT_INPUTS = {
    'docker-compose.yml', 'docker-compose.backend-dev.yml', '.dockerignore', 'backend-repo/Dockerfile',
    'backend-repo/Dockerfile.dev', 'backend-repo/Dockerfile.postgres', 'frontend-fantastic-admin/Dockerfile',
    'scripts/tests/test_container_security.py', '.github/workflows/development-container-security.yml',
    'backend-repo/pom.xml', 'backend-repo/mvnw', 'backend-repo/mvnw.cmd',
    'frontend-fantastic-admin/package.json', 'frontend-fantastic-admin/pnpm-lock.yaml',
    'frontend-fantastic-admin/pnpm-workspace.yaml', 'frontend-fantastic-admin/.node-version',
    'frontend-fantastic-admin/nginx.conf', 'scripts/run_live_e2e.py',
    'frontend-fantastic-admin/scripts/require-package-manager.mjs',
    'backend-repo/src/main/resources/application.properties', 'backend-repo/src/main/resources/logback-spring.xml',
    'vitepress-doc/package.json', 'vitepress-doc/package-lock.json',
    'scripts/dev.py', 'scripts/dev.ps1', 'scripts/smoke_dev.py', 'scripts/engineering_preflight.py',
    'scripts/tests/test_dev.py', 'scripts/tests/test_toolchain_contract.py',
    'scripts/tests/test_development_scope.py', '.github/workflows/quality-gate.yml',
}

def classify_paths(paths, mode='pr') -> dict[str, bool]:
    paths = [p.strip().replace('\\', '/').removeprefix('./') for p in paths if p.strip()]
    frontend, backend = frontend_scope(paths), backend_scope(paths)
    pages_demo_smoke = frontend.build_changed or any(
        path in (PAGES_DEMO_SMOKE_WORKFLOW, '.github/workflows/release-on-version-bump.yml',
                 'scripts/pages_release.py', 'scripts/tests/test_pages_release.py', 'VERSION', 'release-baseline.json',
                 FRONTEND_ROOT + 'e2e/smoke-pages-demo.mjs')
        or (path.startswith(FRONTEND_ROOT) and not path.lower().endswith('.md')
            and not path.startswith((FRONTEND_ROOT + 'e2e/', FRONTEND_ROOT + 'e2e-live/'))
            and not is_presentation_path(path))
        for path in paths
    )
    database_tools = any(p.startswith('mrr-db/') and not p.lower().endswith('.md') for p in paths)
    recovery = any(p.startswith('deploy/windows/') and any(word in p.lower() for word in ('backup', 'restore', 'database'))
                   or p.startswith('scripts/test_windows_') and 'recovery' in p
                   or p in ('.github/workflows/windows-database-recovery.yml', 'deploy/windows/mrrctl.ps1') for p in paths)
    live = requires_real_checks(paths)
    development = any(p in DEVELOPMENT_INPUTS or p.startswith(('backend-repo/.mvn/', 'backend-repo/examples/', 'vitepress-doc/.vitepress/')) for p in paths)
    mock_full, mock_specs = select_plan(paths, critical=frontend.e2e_changed)
    docs = any(p.startswith("vitepress-doc/") or p in ("VERSION", "release-baseline.json") for p in paths)
    security = any(
        p in ('frontend-fantastic-admin/package.json', 'frontend-fantastic-admin/pnpm-lock.yaml',
              'frontend-fantastic-admin/pnpm-workspace.yaml', 'frontend-fantastic-admin/.node-version',
              'vitepress-doc/package.json', 'vitepress-doc/package-lock.json',
              'backend-repo/pom.xml', 'backend-repo/mvnw', 'backend-repo/mvnw.cmd',
              'backend-repo/Dockerfile', 'backend-repo/Dockerfile.dev', 'backend-repo/Dockerfile.postgres',
              'frontend-fantastic-admin/Dockerfile', 'docker-compose.yml', 'docker-compose.backend-dev.yml',
              '.github/workflows/dependency-security.yml', '.github/workflows/quality-gate.yml',
              '.github/actions/setup-maven/action.yml', 'scripts/tests/test_maven_ci_cache.py',
              '.github/dependabot.yml', 'scripts/ci_gate.py', 'scripts/maven_dependency_inventory.py',
              'scripts/tests/test_maven_dependency_inventory.py', 'quality/windows-runtime-sha256.txt',
              '.github/workflows/windows-release-package.yml', 'release-baseline.json', 'VERSION')
        or p.startswith('backend-repo/.mvn/') for p in paths)
    # PR feedback owns mock regression; the complete release already includes it.
    scope = dict(development=development, frontend=frontend.frontend_changed, backend=backend.backend_changed or live or recovery or database_tools,
                 build=frontend.build_changed, postgres=backend.integration_changed or database_tools or live,
                 e2e=mock_full or bool(mock_specs), docs=docs, security=security, candidate_deferred=False,
                 candidate_required=mode in ('pr', 'draft') and needs_release_build(paths),
                 pages_demo_smoke=pages_demo_smoke,
                 integration=live,
                 live=live, windows=any(p.startswith(('deploy/windows/', 'deploy/windows-manager/')) or p in ('scripts/dev.ps1', 'scripts/dev.py') for p in paths),
                 recovery=recovery, release=needs_release_build(paths),
                 tooling=any(p.startswith(('scripts/', '.github/', 'quality/')) for p in paths))
    if mode in ('main', 'integration'):
        ordinary_frontend = (
            frontend.frontend_changed and not frontend.e2e_changed
            and not frontend.build_changed and not backend.backend_changed
            and not any(scope[key] for key in ('live', 'postgres', 'windows', 'recovery',
                                               'development', 'release', 'tooling'))
            and all(is_presentation_path(p) or p.lower().endswith('.md')
                    for p in paths)
        )
        if mode == 'main' and ordinary_frontend:
            # The PR still ran changed lint, type checking and frontend unit tests.
            # Pages validates on PR and deploys after Release; full application checks are deferred,
            # not claimed as passed. Manual integration and release remain comprehensive.
            scope.update(frontend=False, backend=False, integration=False,
                         build=False, postgres=False, live=False)
        elif frontend.frontend_changed or backend.backend_changed or live or database_tools:
            scope.update(integration=True, build=True, postgres=True, live=True)
        scope['release'] = False
        scope['e2e'] = False
    elif mode not in ('pr', 'draft'):
        raise ValueError('Unsupported verification mode.')
    if mode == 'draft' and scope['release']:
        # A deferred candidate is feedback only: pr-gate must fail closed.
        # Ready-for-review triggers a fresh complete cumulative selection.
        scope.update(release=False, candidate_deferred=True)
    # PR 集成 job 只有在前端确有改动时才重新构建前端；
    # main/手动集成若选中真实联调，必须嵌入生产前端。
    scope['integration_frontend'] = scope['integration'] and (mode not in ('pr', 'draft') or frontend.frontend_changed)
    if scope['integration']:
        # Production frontend/backend/live checks share one runner and no large intermediate artifacts.
        scope.update(frontend=False, backend=False)
    if scope['release']:
        # Full candidate validation already covers all application and Windows checks.
        # Native development lifecycle checks are additional to the production candidate.
        native_windows = any(p in ('scripts/dev.py', 'scripts/dev.ps1', 'scripts/tests/test_dev.py')
                             or p.startswith('deploy/windows-manager/') for p in paths)
        scope.update(frontend=False, backend=False, integration=False, integration_frontend=False,
                     windows=native_windows, recovery=False, e2e=False, docs=False)
    return scope


def validate_results(selected: dict, results: dict) -> None:
    if results.get('scope') != 'success':
        raise ValueError('Check scope did not complete successfully.')
    blockers = []
    for job, required in selected.items():
        if type(required) is not bool:
            blockers.append(f'Invalid selection for {job}.')
            continue
        result = results.get(job)
        if result != 'success' and (required or result != 'skipped'):
            blockers.append(f'{job}: required={required}, result={result!r}.')
    if blockers:
        raise ValueError('Quality gate blockers:\n' + '\n'.join(blockers))


def require_candidate_admission(deferred: str, required: str, release_selected: bool) -> None:
    if deferred not in ('true', 'false') or required not in ('true', 'false'):
        raise ValueError('Missing/invalid candidate deferral or requirement output.')
    if deferred == 'true':
        raise ValueError('Draft feedback only: full candidate deferred. Mark ready for review and pass the full cumulative gate before merge.')
    if required == 'true' and not release_selected:
        raise ValueError('Required full candidate was not selected.')


def successful_base(runs: list[dict]) -> str | None:
    return next((r['head_sha'] for r in runs if r.get('conclusion') == 'success'
                 and r.get('event') == 'push' and r.get('head_branch') == 'main'), None)


def git(*args) -> str:
    return subprocess.check_output(['git', *args], text=True, encoding='utf-8').strip()


def main() -> None:
    parser = argparse.ArgumentParser(__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    select = commands.add_parser('scope')
    select.add_argument('--mode', choices=('pr', 'draft', 'main', 'integration'), required=True)
    select.add_argument('--base')
    select.add_argument('--head', default='HEAD')
    select.add_argument('--runs', type=Path)
    select.add_argument('--output', type=Path, required=True)
    check = commands.add_parser('check')
    check.add_argument('needs', type=Path)
    args = parser.parse_args()
    if args.command == 'check':
        needs = json.loads(args.needs.read_text(encoding='utf-8'))
        if needs.get('scope', {}).get('result') != 'success':
            raise ValueError('Check scope did not complete successfully; inspect the scope job first.')
        outputs = needs['scope']['outputs']
        selected = {}
        for job in JOBS:
            value = outputs.get(job)
            if value not in ('true', 'false'):
                raise ValueError(f'Missing/invalid scope output: {job}.')
            selected[job] = value == 'true'
        validate_results(selected, {key: value['result'] for key, value in needs.items()})
        require_candidate_admission(outputs.get('candidate_deferred'), outputs.get('candidate_required'), selected['release'])
        print('All selected checks succeeded.')
        return
    base = args.base
    if args.runs:
        pages = json.loads(args.runs.read_text(encoding='utf-8'))
        if isinstance(pages, dict):
            pages = [pages]
        base = successful_base([r for page in pages for r in page['workflow_runs']])
        if base and subprocess.run(['git', 'merge-base', '--is-ancestor', base, args.head]).returncode:
            base = None
    # No previous green main means verify the entire tree, not merely the last commit.
    raw = (git('diff', '--name-only', '--no-renames', '-z', f'{base}...{args.head}') if base
           else git('ls-tree', '-r', '--name-only', '-z', args.head))
    paths = raw.split('\0')
    scope = classify_paths(paths, args.mode)
    mock_full, mock_specs = select_plan(paths, critical=frontend_scope(paths).e2e_changed)
    if scope['e2e'] and mock_specs:
        existing = set(git('ls-tree', '-r', '--name-only', args.head).splitlines())
        if any(FRONTEND_ROOT + spec not in existing for spec in mock_specs):
            mock_full = True
    with args.output.open('a', encoding='utf-8') as output:
        for key, value in scope.items():
            output.write(f'{key}={str(value).lower()}\n')
        output.write(f'base={base or ""}\n')
        output.write(f'mock_full={str(mock_full).lower()}\n')
        output.write('targeted_e2e_specs=' + json.dumps(mock_specs, separators=(',', ':')) + '\n')
    print(json.dumps(scope, sort_keys=True))


if __name__ == '__main__':
    main()
