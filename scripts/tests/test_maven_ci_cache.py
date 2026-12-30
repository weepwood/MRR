"""Keep dependency inventory and actual Maven builds out of each other's caches."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / '.github/workflows'
ACTION = ROOT / '.github/actions/setup-maven/action.yml'


class MavenCacheContract(unittest.TestCase):
    def test_maven_setup_has_isolated_cache_namespaces(self):
        action = ACTION.read_text()
        self.assertIn('uses: actions/setup-java@v6', action)
        self.assertNotIn('cache: maven', action)
        self.assertIn('path: ~/.m2/repository', action)
        self.assertIn('path: ~/.m2/wrapper/dists', action)
        self.assertIn('mrr-maven-v2-${{ runner.os }}-${{ runner.arch }}-temurin21-${{ inputs.role }}-', action)
        self.assertIn("hashFiles('backend-repo/pom.xml')", action)
        self.assertIn("inputs.role }}-${{ hashFiles('backend-repo/.mvn/wrapper/maven-wrapper.properties') }}-", action)
        self.assertIn('restore-keys:', action)
        self.assertNotIn('setup-java-Linux', action)

    def test_cross_role_restore_is_limited_to_same_full_build_inputs(self):
        action = (ROOT / '.github/actions/setup-maven/action.yml').read_text()
        lines = action.split('restore-keys: |', 1)[1].split('- name:', 1)[0].strip().splitlines()
        self.assertEqual(len(lines), 2)
        self.assertIn('-temurin21-verify-full-', lines[0])
        self.assertIn("hashFiles('backend-repo/pom.xml')", lines[0])
        self.assertIn('inputs.role', lines[1])
        for key in lines:
            self.assertIn('runner.arch', key)
            self.assertIn('runner.os', key)
            self.assertIn("hashFiles('backend-repo/.mvn/wrapper/maven-wrapper.properties')", key)
        self.assertNotIn('target/', action)

    def test_retries_are_limited_to_resolver_transport(self):
        action = ACTION.read_text()
        self.assertIn('MAVEN_ARGS=%s%s', action)
        self.assertIn('aether.transport.http.retryHandler.count=4', action)
        self.assertIn('aether.transport.http.retryHandler.interval=10000', action)
        self.assertIn('aether.transport.http.retryHandler.intervalMax=60000', action)
        self.assertNotIn('mvnw', action)
        self.assertNotIn('continue-on-error', action)

    def test_all_maven_workflows_use_shared_setup(self):
        roles = {
            'dependency-security.yml': 'inventory',
            'windows-release-package.yml': "${{ inputs.full && 'verify-full' || 'verify-fast' }}",
            'quality-gate.yml': "${{ matrix.shard == 'postgres' && 'postgres-tests' || ((needs.scope.outputs.postgres == 'true' || needs.scope.outputs.recovery == 'true') && 'unit-package' || 'unit') }}",
            'backend-normalization-check.yml': 'normalization',
            'standalone-jar-release.yml': 'standalone',
            'version-build.yml': 'package',
            'live-e2e.yml': 'package',
            'windows-database-recovery.yml': 'package',
        }
        for name, role in roles.items():
            with self.subTest(workflow=name):
                source = (WORKFLOWS / name).read_text()
                self.assertIn('uses: ./.github/actions/setup-maven', source)
                self.assertIn(f'role: {role}', source)
                self.assertNotIn('cache: maven', source)
        for path in WORKFLOWS.glob('*.yml'):
            self.assertNotIn('cache: maven', path.read_text(), path.name)

    def test_artifact_consumers_do_not_save_empty_dependency_caches(self):
        self.assertIn("cache-dependencies: ${{ inputs.backend_artifact == '' }}", (WORKFLOWS / 'live-e2e.yml').read_text())
        self.assertIn("cache-dependencies: ${{ inputs.backend_artifact == '' && inputs.candidate_artifact == '' }}", (WORKFLOWS / 'windows-database-recovery.yml').read_text())

    def test_release_scope_covers_shared_setup(self):
        from scripts.ci_build_scope import needs_release_build
        self.assertTrue(needs_release_build(['.github/actions/setup-maven/action.yml']))
        self.assertTrue(needs_release_build(['scripts/tests/test_maven_ci_cache.py']))
