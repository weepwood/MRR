from pathlib import Path
from itertools import product
import re
import unittest

from scripts.ci_build_scope import needs_release_build

ROOT = Path(__file__).resolve().parents[2]


class CiBuildReuseTest(unittest.TestCase):
    def test_ordinary_application_changes_use_quality_gate_not_full_offline_builds(self):
        for path in ("backend-repo/src/main/java/example/Example.java",
                     "frontend-fantastic-admin/src/views/example/index.vue"):
            self.assertFalse(needs_release_build([path]))
        for path in ("backend-repo/pom.xml", "deploy/windows/install.ps1",
                     "frontend-fantastic-admin/vite.config.ts",
                     "frontend-fantastic-admin/.env.production", "frontend-fantastic-admin/.node-version",
                     "frontend-fantastic-admin/tsconfig.app.json", "frontend-fantastic-admin/postcss.config.js",
                     "frontend-fantastic-admin/uno.config.ts", "frontend-fantastic-admin/index.html",
                     "frontend-fantastic-admin/public/favicon.svg", "frontend-fantastic-admin/src/assets/test.svg",
                     "backend-repo/.mvn/wrapper/maven-wrapper.properties"):
            self.assertFalse(needs_release_build([path]), path)
        for path in ("scripts/ci_build_scope.py", "scripts/build_standalone_jar.py",
                     "scripts/embed_frontend_in_jar.py", "scripts/release_baseline.py"):
            self.assertTrue(needs_release_build([path]), path)

    def test_mock_regression_owner_and_draft_admission_are_explicit(self):
        quality = (ROOT / ".github/workflows/quality-gate.yml").read_text(encoding="utf-8")
        pages = (ROOT / ".github/workflows/deploy-pages-demo.yml").read_text(encoding="utf-8")
        self.assertIn("ready_for_review", quality)
        self.assertIn("converted_to_draft", quality)
        self.assertIn("  e2e:", quality)
        self.assertIn("  docs:", quality)
        self.assertIn("candidate_deferred", quality)
        self.assertNotIn("ci_targeted_e2e.py run", pages)
        self.assertIn("smoke-pages-demo.mjs", pages)

    def test_candidate_owns_tooling_and_selected_recovery_uses_verified_jar(self):
        quality = (ROOT / ".github/workflows/quality-gate.yml").read_text()
        package = (ROOT / ".github/workflows/windows-release-package.yml").read_text()
        self.assertIn("steps.scope.outputs.tooling == 'true' && steps.scope.outputs.release != 'true'", quality)
        self.assertIn('if [ "${FULL}" = true ]; then python -m unittest discover', package)
        self.assertIn("share_backend: ${{ needs.scope.outputs.recovery == 'true' }}", quality)
        self.assertIn("if: inputs.share_backend && !inputs.full", package)
        self.assertIn("path: ${{ env.BACKEND_JAR }}", package)
        recovery = quality.split('  recovery:\n', 1)[1].split('  release:\n', 1)[0]
        self.assertIn('needs: [scope, backend, integration]', recovery)
        self.assertIn('!cancelled()', recovery)
        for owner in ('backend', 'integration'):
            self.assertIn(f"needs.{owner}.result == 'success'", recovery)
        name = 'backend-${{ github.run_id }}-${{ github.sha }}'
        self.assertIn(name, package)
        self.assertIn(name, recovery)
        self.assertNotIn('-DskipTests', quality)

    def test_manual_integration_uses_distinct_check_name(self):
        workflow = (ROOT / ".github/workflows/quality-gate.yml").read_text(encoding="utf-8")
        summary = workflow.split("  pr-gate:", 1)[1]
        self.assertIn("name: ${{ github.event_name == 'workflow_dispatch' && 'manual-integration-gate' || 'pr-gate' }}", summary)

    def test_pr_summary_always_runs_and_checks_selected_jobs(self):
        workflow = (ROOT / ".github/workflows/quality-gate.yml").read_text(encoding="utf-8")
        trigger = workflow.split("permissions:", 1)[0]
        self.assertNotIn("paths:", trigger)
        summary = workflow.split("  pr-gate:", 1)[1]
        self.assertIn("if: always()", summary)
        self.assertIn("python -m scripts.ci_gate check", summary)
        release = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        self.assertNotIn("pull_request:", release.split('permissions:', 1)[0])

    def test_candidate_checks_backend_configuration_before_artifact_steps(self):
        package = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        identity = package.split("- name: Verify backend build identity", 1)[1].split("- name:", 1)[0]
        self.assertNotRegex(identity, r"(?m)^\s+if:")
        self.assertIn("verify_local_config_excluded", identity)
        self.assertIn('"${BACKEND_JAR}"', identity)
        self.assertLess(package.index("verify_local_config_excluded"), package.index("- name: Share candidate files"))
        self.assertLess(package.index("verify_local_config_excluded"), package.index("- name: Share only the candidate JAR"))

    def test_pr_mock_regression_and_full_candidate_are_distinct(self):
        quality = (ROOT / ".github/workflows/quality-gate.yml").read_text(encoding="utf-8")
        self.assertNotIn("pnpm test:e2e", quality)
        self.assertIn("live_checks: ${{ github.event_name != 'pull_request' || needs.scope.outputs.candidate_deferred == 'true' }}", quality)
        self.assertIn("full: ${{ fromJSON(needs.scope.outputs.mock_full) }}", quality)
        self.assertIn("specs: ${{ needs.scope.outputs.targeted_e2e_specs }}", quality)

        package = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        mock_e2e = package.split("  mock:", 1)[1].split("  build:", 1)[0]
        self.assertIn("if: inputs.full && !inputs.mock_in_parent", mock_e2e)
        self.assertIn("mock_in_parent:\n        type: boolean\n        default: false", package)
        self.assertNotIn("mock_in_parent:", package.split("  workflow_dispatch:", 1)[1])
        validation = (ROOT / ".github/workflows/release-validation.yml").read_text()
        self.assertIn("mock_in_parent: true", validation)
        self.assertIn("  mock:\n    uses: ./.github/workflows/mock-chromium.yml", validation)
        self.assertIn("  recovery:\n    needs: candidate\n", validation)
        self.assertIn("needs: [candidate, recovery, mock]", validation)
        self.assertIn("MOCK: ${{ needs.mock.result }}", validation)
        self.assertIn('&& test "${MOCK}" = success', validation)
        self.assertIn("uses: ./.github/workflows/mock-chromium.yml", mock_e2e)
        self.assertNotIn("needs:", mock_e2e)
        self.assertNotIn("Full mock-backed browser tests", package)
        real_e2e = package.split("- name: Real login, import, query and refusal", 1)[1]
        self.assertIn("if: inputs.full || inputs.live_checks", real_e2e)

    def test_pages_demo_pr_job_is_skipped_for_style_only_changes(self):
        workflow = (ROOT / ".github/workflows/deploy-pages-demo.yml").read_text(encoding="utf-8")
        self.assertIn("pages_demo_smoke: ${{ steps.select.outputs.pages_demo_smoke }}", workflow)
        self.assertIn("!cancelled() && needs.scope.result == 'success'", workflow)
        self.assertIn("github.event_name != 'pull_request' || needs.scope.outputs.pages_demo_smoke != 'false'", workflow)
        self.assertIn("python3 -m scripts.ci_gate scope --mode pr", workflow)
        scope = workflow.split("  build:", 1)[0]
        self.assertIn("fetch-depth: 0", scope)
        self.assertNotIn("ref: ${{ github.event.pull_request.head.sha }}", scope)

    def test_main_and_manual_scope_have_distinct_verification_modes(self):
        quality = (ROOT / ".github/workflows/quality-gate.yml").read_text(encoding="utf-8")
        self.assertIn("--mode main --runs main-runs.json", quality)
        self.assertIn("--mode integration --output", quality)
        self.assertNotIn("--mode integration --runs main-runs.json", quality)
        read = quality.split("- name: Read last successful main quality gate", 1)[1].split("- name:", 1)[0]
        self.assertIn("if: github.event_name == 'push'", read)

    def test_pr_integration_skips_frontend_only_when_nothing_consumes_it(self):
        quality = (ROOT / ".github/workflows/quality-gate.yml").read_text(encoding="utf-8")
        self.assertIn("integration_frontend: ${{ steps.scope.outputs.integration_frontend }}", quality)
        integration = quality.split("  integration:", 1)[1].split("\n  windows:", 1)[0]
        self.assertIn("frontend_checks: ${{ github.event_name != 'pull_request' || needs.scope.outputs.integration_frontend == 'true' }}",
                      integration)

        package = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        triggers = package.split("permissions:", 1)[0]
        # workflow_call 与 workflow_dispatch 两种入口都必须默认执行前端，未显式传入时不能跳过
        self.assertEqual(2, triggers.count("frontend_checks:"))
        self.assertEqual(2, len(re.findall(r"frontend_checks:\n\s+type: boolean\n\s+default: true\n", triggers)))
        frontend = package.split("- name: Embed verified frontend", 1)[1].split("- name:", 1)[0]
        self.assertIn("if: inputs.full || inputs.live_checks || inputs.frontend_checks", frontend)

    def test_pnpm_cache_is_enabled_only_when_frontend_dependencies_are_installed(self):
        package = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        setup = package.split("- uses: actions/setup-node@v7", 1)[1].split("\n      - ", 1)[0]
        frontend = package.split("- name: Embed verified frontend", 1)[1].split("- name:", 1)[0]
        cache = re.search(r"^\s+cache:\s*(.*?)\s*$", setup, re.MULTILINE).group(1)
        frontend_if = re.search(r"^\s+if:\s*(.*?)\s*$", frontend, re.MULTILINE).group(1)

        def resolve_condition(expression, inputs):
            terms = [term.strip() for term in expression.split("||")]
            self.assertTrue(all(re.fullmatch(r"inputs\.(?:full|live_checks|frontend_checks)", term)
                                for term in terms), expression)
            return any(inputs[term.removeprefix("inputs.")] for term in terms)

        def resolve_cache(expression, inputs):
            if expression == "pnpm":
                return expression
            conditional = re.fullmatch(
                r"\$\{\{\s*\(\s*(.*?)\s*\)\s*&&\s*'pnpm'\s*\|\|\s*''\s*\}\}", expression
            )
            self.assertIsNotNone(conditional, expression)
            return "pnpm" if resolve_condition(conditional.group(1), inputs) else ""

        self.assertIn("node-version-file: frontend-fantastic-admin/.node-version", setup)
        self.assertIn("cache-dependency-path: frontend-fantastic-admin/pnpm-lock.yaml", setup)
        # setup-node v7 can otherwise auto-enable npm caching from a root package.json.
        self.assertRegex(setup, r"(?m)^\s+package-manager-cache:\s*false\s*$")
        driver = (ROOT / "scripts/ci_verify_application.sh").read_text()
        self.assertIn("pnpm install --frozen-lockfile", driver)
        self.assertIn("FRONTEND: ${{ " + frontend_if + " }}", package)
        for full, live_checks, frontend_checks in product((False, True), repeat=3):
            inputs = dict(full=full, live_checks=live_checks, frontend_checks=frontend_checks)
            with self.subTest(**inputs):
                frontend_required = full or live_checks or frontend_checks
                self.assertEqual(frontend_required, resolve_condition(frontend_if, inputs))
                self.assertEqual("pnpm" if frontend_required else "", resolve_cache(cache, inputs))

    def test_main_integration_skips_jacoco_but_full_candidate_keeps_coverage(self):
        package = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        self.assertIn("run: bash scripts/ci_verify_application.sh", package)
        backend = (ROOT / "scripts/ci_verify_application.sh").read_text()
        self.assertIn('if [ "${FULL}" != true ]; then', backend)
        self.assertIn("verify_args+=(-Djacoco.skip=true)", backend)
        self.assertIn('"${verify_args[@]}"', backend)
        self.assertIn('if [ "${FULL}" = true ]; then', backend)
        self.assertIn("jacoco_coverage.py", backend)

    def test_windows_and_standalone_share_the_verified_jar(self):
        workflow = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        self.assertIn('python scripts/build_standalone_jar.py build', workflow)
        self.assertIn('--source "${BACKEND_JAR}"', workflow)
        self.assertIn('steps.standalone.outputs.jar_name', workflow)
        self.assertIn('scripts.run_live_e2e', workflow)
        self.assertIn('--embedded', workflow)
        self.assertIn('scripts.release_candidate manifest', workflow)

    def test_live_only_checks_install_their_browser_before_running(self):
        workflow = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        setup_name = "- name: Install Chromium for selected browser checks"
        self.assertIn(setup_name, workflow)
        setup = workflow.split(setup_name, 1)[1].split("- name:", 1)[0]
        self.assertIn("if: inputs.full || inputs.live_checks", setup)
        self.assertIn("working-directory: frontend-fantastic-admin", setup)
        self.assertIn("pnpm exec playwright install --with-deps chromium", setup)
        self.assertEqual(workflow.count("pnpm exec playwright install --with-deps chromium"), 1)
        self.assertLess(workflow.index(setup_name), workflow.index("- name: Real login, import, query and refusal"))

    def test_legacy_standalone_and_normalization_workflows_are_manual(self):
        for name in ("standalone-jar-release.yml", "backend-normalization-check.yml"):
            trigger = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8").split("permissions:", 1)[0]
            self.assertNotIn("pull_request:", trigger)
            self.assertNotIn("push:", trigger)
            self.assertIn("workflow_dispatch:", trigger)

    def test_runtime_cache_does_not_replace_digest_validation(self):
        self.assertTrue(needs_release_build(["quality/windows-runtime-sha256.txt"]))
        manifest = (ROOT / "quality/windows-runtime-sha256.txt").read_text(encoding="utf-8")
        self.assertEqual({"nginx.zip", "WinSW-x64.exe", "LICENSE.txt"},
                         {line.split()[1] for line in manifest.splitlines()})
        self.assertTrue(all(re.fullmatch(r"[0-9a-f]{64}  [A-Za-z0-9.-]+", line)
                            for line in manifest.splitlines()))
        package = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        cache = package.split("- name: Cache pinned Windows runtime downloads", 1)[1].split("- name:", 1)[0]
        self.assertIn("hashFiles('quality/windows-runtime-sha256.txt')", cache)
        self.assertNotIn("restore-keys", cache)
        verify = package.split("- name: Verify pinned runtime on every cache hit or download and extract", 1)[1].split("- name:", 1)[0]
        self.assertIn("if: inputs.full", verify)
        self.assertNotIn("cache-hit", verify)
        self.assertLess(verify.index("sha256sum --strict -c ../../quality/windows-runtime-sha256.txt"),
                        verify.index("unzip -q"))

    def test_full_mock_runs_eight_required_shards_and_targeted_runs_once(self):
        workflow = (ROOT / ".github/workflows/frontend-mock.yml").read_text(encoding="utf-8")
        trigger = workflow.split("permissions:", 1)[0]
        self.assertIn("workflow_dispatch:", trigger)
        self.assertNotIn("pull_request:", trigger)
        self.assertNotIn("push:", trigger)
        self.assertRegex(trigger, r"shard_probe:\n(?:.*\n)*?\s+default: false")
        self.assertIn("inputs.shard_probe || !inputs.cross_browser", workflow)
        probe = (ROOT / ".github/workflows/mock-chromium.yml").read_text(encoding="utf-8")
        self.assertIn("fromJSON(inputs.full && '[1,2,3,4,5,6,7,8]' || '[1]')", probe)
        self.assertIn("python3 ../scripts/ci_targeted_e2e.py run", probe)
        self.assertIn("python3 ../scripts/ci_browser_report.py", probe)
        self.assertIn("fail-fast: false", probe)
        self.assertIn('--project=chromium --workers=2 --shard="${SHARD}/${TOTAL}"', probe)
        self.assertIn("test-results/e2e-junit.xml", probe)
        self.assertNotIn("continue-on-error", probe)

    def test_mock_reports_preserve_identity_and_retry_evidence(self):
        config = (ROOT / "frontend-fantastic-admin/playwright.config.ts").read_text(encoding="utf-8")
        self.assertIn("['json', { outputFile: 'test-results/e2e-results.json' }]", config)
        for name in ("quality-gate.yml", "windows-release-package.yml", "frontend-mock.yml"):
            workflow = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8")
            self.assertEqual(workflow.count("uses: ./.github/workflows/mock-chromium.yml"), 1)
        shared = (ROOT / ".github/workflows/mock-chromium.yml").read_text(encoding="utf-8")
        self.assertIn("frontend-fantastic-admin/test-results/e2e-results.json", shared)

    def test_monitoring_does_not_duplicate_application_compilation(self):
        workflow = (ROOT / ".github/workflows/monitoring-validation.yml").read_text(encoding="utf-8")
        self.assertNotIn("mvn ", workflow)
        self.assertNotIn("pnpm build", workflow)
        self.assertIn("check config", workflow)
