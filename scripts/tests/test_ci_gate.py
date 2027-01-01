import unittest
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from unittest.mock import patch

from scripts.ci_gate import classify_paths, validate_results, successful_base, require_candidate_admission, main


class CiGateTest(unittest.TestCase):
    def test_main_cli_includes_application_changes_before_cancelled_run_even_when_latest_commit_is_docs(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)

            def git(*args):
                return subprocess.check_output(['git', '-c', 'commit.gpgsign=false',
                                                '-c', 'core.hooksPath=' + str(root / 'empty-hooks'),
                                                *args], cwd=root, text=True).strip()

            git('init', '-q', '-b', 'main')
            git('config', 'user.name', 'Synthetic CI')
            git('config', 'user.email', 'synthetic@example.invalid')
            (root / 'README.md').write_text('initial', encoding='utf-8')
            git('add', '.')
            git('commit', '-qm', 'initial')
            base = git('rev-parse', 'HEAD')
            frontend = root / 'frontend-fantastic-admin/src/utils'
            frontend.mkdir(parents=True)
            (frontend / 'date.ts').write_text('export const synthetic = 1', encoding='utf-8')
            git('add', '.')
            git('commit', '-qm', 'application')
            cancelled = git('rev-parse', 'HEAD')
            (root / 'README.md').write_text('latest change is only docs', encoding='utf-8')
            git('add', '.')
            git('commit', '-qm', 'docs')
            runs = root / 'runs.json'
            runs.write_text(json.dumps({'workflow_runs': [
                dict(head_sha=cancelled, conclusion='cancelled', event='push', head_branch='main'),
                dict(head_sha=base, conclusion='success', event='push', head_branch='main'),
            ]}), encoding='utf-8')
            output = root / 'outputs.txt'
            previous = Path.cwd()
            try:
                os.chdir(root)
                with patch.object(sys, 'argv', ['ci_gate', 'scope', '--mode', 'main',
                                               '--runs', str(runs), '--output', str(output)]):
                    main()
            finally:
                os.chdir(previous)
            self.assertIn('integration=true', output.read_text(encoding='utf-8'))
            self.assertIn('base=' + base, output.read_text(encoding='utf-8'))

    def test_draft_feedback_defers_full_candidate_but_never_grants_merge_admission(self):
        paths = ['release-baseline.json',
                 'backend-repo/src/main/java/com/weepwood/imgapi/interceptors/LogInterceptor.java',
                 'frontend-fantastic-admin/e2e/list-workspace-ui.spec.ts']
        draft = classify_paths(paths, mode='draft')
        self.assertFalse(draft['release'])
        self.assertTrue(draft['candidate_deferred'])
        self.assertTrue(draft['candidate_required'])
        self.assertTrue(draft['integration'])
        self.assertTrue(draft['postgres'])
        self.assertTrue(draft['live'])
        self.assertTrue(draft['e2e'])
        self.assertTrue(draft['docs'])
        ready = classify_paths(paths, mode='pr')
        self.assertTrue(ready['release'])
        self.assertFalse(ready['candidate_deferred'])
        self.assertTrue(ready['candidate_required'])
        self.assertFalse(ready['e2e'])
        self.assertFalse(ready['docs'])

    def test_deferred_or_missing_candidate_admission_fails_closed(self):
        for value in ('true', '', None, 'unknown'):
            with self.subTest(value=value), self.assertRaises(ValueError):
                require_candidate_admission(value, 'true', False)
        require_candidate_admission('false', 'false', False)
        require_candidate_admission('false', 'true', True)
        with self.assertRaisesRegex(ValueError, 'not selected'):
            require_candidate_admission('false', 'true', False)
        with self.assertRaises(ValueError):
            require_candidate_admission('false', None, False)

    def test_cli_gate_rejects_deferred_candidate_and_missing_browser_result(self):
        from scripts.ci_gate import JOBS
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / 'needs.json'
            outputs = {job: 'false' for job in JOBS}
            outputs.update(e2e='true', candidate_deferred='false', candidate_required='false')
            needs = {job: {'result': 'skipped'} for job in JOBS}
            needs['e2e']['result'] = 'success'
            needs['scope'] = {'result': 'success', 'outputs': outputs}
            def run_gate():
                file.write_text(json.dumps(needs), encoding='utf-8')
                with patch.object(sys, 'argv', ['ci_gate', 'check', str(file)]):
                    main()
            run_gate()
            outputs['candidate_deferred'] = 'true'
            outputs['candidate_required'] = 'true'
            with self.assertRaisesRegex(ValueError, 'Draft feedback only'):
                run_gate()
            outputs['candidate_deferred'] = 'false'
            with self.assertRaisesRegex(ValueError, 'not selected'):
                run_gate()
            outputs['candidate_required'] = 'false'
            needs.pop('e2e')
            with self.assertRaisesRegex(ValueError, 'e2e'):
                run_gate()
            needs['e2e'] = {'result': 'success'}
            outputs.pop('candidate_deferred')
            with self.assertRaisesRegex(ValueError, 'deferral'):
                run_gate()

    def test_real_cumulative_draft_and_ready_scope_retains_old_release_requirement(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def git(*args):
                return subprocess.check_output(['git', '-c', 'commit.gpgsign=false',
                                                '-c', 'core.hooksPath=' + str(root / 'empty-hooks'),
                                                *args], cwd=root, text=True).strip()
            git('init', '-q', '-b', 'main')
            git('config', 'user.name', 'Synthetic CI')
            git('config', 'user.email', 'synthetic@example.invalid')
            (root / 'README.md').write_text('initial')
            git('add', '.')
            git('commit', '-qm', 'initial')
            base = git('rev-parse', 'HEAD')
            (root / 'release-baseline.json').write_text('{}')
            git('add', '.')
            git('commit', '-qm', 'release input')
            (root / 'README.md').write_text('latest documentation only')
            git('add', 'README.md')
            git('commit', '-qm', 'docs only')
            previous = Path.cwd()
            try:
                os.chdir(root)
                for mode, required, deferred in [('draft', 'false', 'true'), ('pr', 'true', 'false')]:
                    output = root / (mode + '.txt')
                    with patch.object(sys, 'argv', ['ci_gate', 'scope', '--mode', mode,
                                                   '--base', base, '--output', str(output)]):
                        main()
                    selected = dict(line.split('=', 1) for line in output.read_text().splitlines())
                    self.assertEqual(required, selected['release'])
                    self.assertEqual(deferred, selected['candidate_deferred'])
                    self.assertEqual('true', selected['candidate_required'])
                    self.assertEqual(base, selected['base'])
            finally:
                os.chdir(previous)

    def test_selector_edit_cannot_omit_full_mock_feedback(self):
        for path in ("scripts/ci_targeted_e2e.py", "scripts/frontend_test_scope.py"):
            with self.subTest(path=path):
                scope = classify_paths([path], mode="draft")
                self.assertTrue(scope["e2e"])

    def test_mock_test_only_change_does_not_rebuild_static_pages(self):
        scope = classify_paths(['frontend-fantastic-admin/e2e/list-workspace-ui.spec.ts'])
        self.assertTrue(scope['e2e'])
        self.assertFalse(scope['pages_demo_smoke'])

    def test_docs_have_independent_build_and_e2e_is_not_duplicated_by_candidate(self):
        self.assertTrue(classify_paths(['vitepress-doc/internal/runbook.md'])['docs'])
        self.assertTrue(classify_paths(['frontend-fantastic-admin/e2e/list-workspace-ui.spec.ts'])['e2e'])
        full = classify_paths(['release-baseline.json', 'frontend-fantastic-admin/e2e/list-workspace-ui.spec.ts'])
        self.assertTrue(full['release'])
        self.assertFalse(full['e2e'])

    def test_docs_and_version_do_not_build_applications(self):
        for path in ('README.md', 'vitepress-doc/user-guide/index.md', 'VERSION', 'release-notes/1.0.0.md'):
            with self.subTest(path=path):
                scope = classify_paths([path])
                self.assertFalse(any(scope[key] for key in ('frontend', 'backend', 'live', 'recovery', 'release')))

    def test_small_frontend_change_only_runs_fast_frontend_checks(self):
        for path in ('frontend-fantastic-admin/src/views/users/index.vue',
                     'frontend-fantastic-admin/src/assets/styles/globals.css'):
            scope = classify_paths([path])
            self.assertTrue(scope['frontend'])
            self.assertFalse(any(scope[key] for key in ('build', 'backend', 'live', 'postgres', 'windows', 'recovery', 'release')))

    def test_pages_demo_smoke_skips_only_pure_styles_and_docs(self):
        scope = classify_paths([
            'frontend-fantastic-admin/src/assets/styles/tokens.css',
            'frontend-fantastic-admin/src/assets/styles/components/forms.scss',
            'frontend-fantastic-admin/DESIGN.md',
        ])
        self.assertTrue(scope['frontend'])
        self.assertFalse(scope['pages_demo_smoke'])

    def test_pages_demo_smoke_runs_for_critical_flows_and_demo_configuration(self):
        for path in (
            'frontend-fantastic-admin/src/router/guards.ts',
            'frontend-fantastic-admin/src/mock/scan-img.ts',
            'frontend-fantastic-admin/.env.pages.example',
            'frontend-fantastic-admin/e2e/smoke-pages-demo.mjs',
            '.github/workflows/deploy-pages-demo.yml',
            '.github/workflows/release-on-version-bump.yml',
            'scripts/pages_release.py',
            'scripts/tests/test_pages_release.py',
            'VERSION',
            'release-baseline.json',
        ):
            with self.subTest(path=path):
                self.assertTrue(classify_paths([path])['pages_demo_smoke'])

    def test_pages_demo_smoke_fails_closed_when_behavior_and_styles_are_mixed(self):
        scope = classify_paths([
            'frontend-fantastic-admin/src/assets/styles/tokens.css',
            'frontend-fantastic-admin/src/router/guards.ts',
        ])
        self.assertTrue(scope['pages_demo_smoke'])

    def test_security_audit_survives_release_scope_and_draft_deferral(self):
        for mode in ('pr', 'draft', 'main', 'integration'):
            for path in ('frontend-fantastic-admin/pnpm-lock.yaml',
                         'vitepress-doc/package-lock.json', 'backend-repo/pom.xml',
                         '.github/workflows/dependency-security.yml', 'release-baseline.json'):
                with self.subTest(mode=mode, path=path):
                    self.assertTrue(classify_paths([path], mode)['security'])
        self.assertFalse(classify_paths(['README.md'])['security'])
        self.assertFalse(classify_paths(['frontend-fantastic-admin/src/utils/date.ts'])['security'])

    def test_build_dependencies_require_production_build(self):
        scope = classify_paths(['frontend-fantastic-admin/pnpm-lock.yaml'])
        self.assertTrue(scope['frontend'])
        self.assertTrue(scope['build'])

    def test_authentication_and_sql_cannot_hide_as_ordinary_business_changes(self):
        for path in ('backend-repo/src/main/java/com/weepwood/imgapi/service/impl/AuthServiceImpl.java',
                     'backend-repo/src/main/java/com/weepwood/imgapi/mapper/ScanMapper.java',
                     'backend-repo/src/main/java/com/weepwood/imgapi/service/importer/TabularImportFileReader.java'):
            scope = classify_paths([path])
            self.assertTrue(scope['postgres'], path)
        frontend_scope = classify_paths(['frontend-fantastic-admin/src/router/guards.ts'])
        self.assertTrue(frontend_scope['frontend'])
        self.assertFalse(frontend_scope['live'])
        self.assertTrue(frontend_scope['e2e'])

    def test_existing_identity_entrypoints_require_real_checks(self):
        for path in ('backend-repo/src/main/java/com/weepwood/imgapi/utils/JwtUtil.java',
                     'backend-repo/src/main/java/com/weepwood/imgapi/controller/UserController.java',
                     'backend-repo/src/main/java/com/weepwood/imgapi/utils/PasswordUtil.java'):
            with self.subTest(path=path):
                scope = classify_paths([path])
                self.assertTrue(scope['integration'])
                self.assertTrue(scope['postgres'])

    def test_frontend_identity_flows_keep_unit_and_mock_browser_checks(self):
        for path in ('frontend-fantastic-admin/src/utils/auth-storage.ts',
                     'frontend-fantastic-admin/src/utils/composables/useAuth.ts',
                     'frontend-fantastic-admin/src/utils/permission.ts',
                     'frontend-fantastic-admin/src/utils/session.ts',
                     'frontend-fantastic-admin/src/utils/unauthorized-session.ts',
                     'frontend-fantastic-admin/src/views/patients/components/PatientImportDialog.vue',
                     'frontend-fantastic-admin/src/views/data-exchange/components/DatasetImportPanel.vue',
                     'frontend-fantastic-admin/src/views/password/change-required.vue',
                     'frontend-fantastic-admin/src/ui/components/FaAuth/index.vue',
                     'frontend-fantastic-admin/src/views/login.vue',
                     'frontend-fantastic-admin/e2e/login.spec.ts'):
            with self.subTest(path=path):
                scope = classify_paths([path])
                self.assertTrue(scope['frontend'])
                self.assertFalse(scope['integration'])
                self.assertTrue(scope['e2e'])

    def test_backend_only_identity_pr_does_not_rebuild_unchanged_frontend(self):
        scope = classify_paths(['backend-repo/src/main/java/com/weepwood/imgapi/controller/UserController.java'])
        self.assertTrue(scope['integration'])
        self.assertFalse(scope['integration_frontend'])

    def test_identity_pr_with_frontend_changes_keeps_frontend_checks_in_integration(self):
        scope = classify_paths(['backend-repo/src/main/java/com/weepwood/imgapi/controller/UserController.java',
                                'frontend-fantastic-admin/src/views/users/index.vue'])
        self.assertTrue(scope['integration'])
        # frontend job 被集成 job 取代，前端检查必须在集成 job 中继续执行
        self.assertFalse(scope['frontend'])
        self.assertTrue(scope['integration_frontend'])

    def test_frontend_only_or_docs_pr_never_selects_integration_frontend(self):
        for path in ('frontend-fantastic-admin/src/views/users/index.vue', 'README.md'):
            with self.subTest(path=path):
                self.assertFalse(classify_paths([path])['integration_frontend'])

    def test_ordinary_frontend_pr_keeps_unit_checks_without_duplicate_pages_build(self):
        for path in ('frontend-fantastic-admin/src/views/help/index.vue',
                     'frontend-fantastic-admin/src/assets/styles/globals.css',
                     'frontend-fantastic-admin/src/components/MrrMetricCard/index.vue'):
            with self.subTest(path=path):
                scope = classify_paths([path])
                self.assertTrue(scope['frontend'])
                self.assertFalse(scope['pages_demo_smoke'])

    def test_main_push_defers_ordinary_frontend_repeat_to_release(self):
        for path in ('frontend-fantastic-admin/src/views/help/index.vue',
                     'frontend-fantastic-admin/src/assets/styles/globals.css',
                     'frontend-fantastic-admin/src/components/MrrMetricCard/index.vue'):
            with self.subTest(path=path):
                scope = classify_paths([path, 'README.md'], mode='main')
                self.assertFalse(any(scope[key] for key in (
                    'frontend', 'backend', 'integration', 'build', 'postgres', 'live',
                    'release', 'recovery', 'windows', 'development')))
                self.assertTrue(classify_paths([path], mode='integration')['integration'])

    def test_business_pages_and_unknown_frontend_paths_do_not_use_presentation_fast_path(self):
        for path in (
            'frontend-fantastic-admin/src/views/users/index.vue',
            'frontend-fantastic-admin/src/views/patients/index.vue',
            'frontend-fantastic-admin/src/views/idcard/index.vue',
            'frontend-fantastic-admin/src/views/idcard/ScanWorkspace.vue',
            'frontend-fantastic-admin/src/views/statistics/archive.vue',
            'frontend-fantastic-admin/src/views/settings/index.vue',
            'frontend-fantastic-admin/src/views/operations-center/index.vue',
            'frontend-fantastic-admin/src/components/MrrStorageBrowser/index.vue',
            'frontend-fantastic-admin/src/components/AccountButton/index.vue',
            'frontend-fantastic-admin/src/components/UnknownComponent/index.vue',
            'frontend-fantastic-admin/src/assets/unknown.ts',
            'frontend-fantastic-admin/src/api/modules/search.ts',
        ):
            with self.subTest(path=path):
                self.assertTrue(classify_paths([path])['pages_demo_smoke'])
                scope = classify_paths([path], mode='main')
                self.assertTrue(all(scope[k] for k in ('integration', 'build', 'postgres', 'live')))

    def test_main_push_keeps_integration_for_critical_or_uncertain_changes(self):
        for paths in (
            ['frontend-fantastic-admin/src/router/guards.ts'],
            ['frontend-fantastic-admin/src/api/modules/search.ts'],
            ['frontend-fantastic-admin/src/store/modules/user.ts'],
            ['frontend-fantastic-admin/src/views/login.vue'],
            ['frontend-fantastic-admin/src/utils/date.ts'],
            ['frontend-fantastic-admin/pnpm-lock.yaml'],
            ['frontend-fantastic-admin/src/views/help/index.vue',
             'backend-repo/src/main/java/example/Example.java'],
            ['frontend-fantastic-admin/src/views/help/index.vue', 'unknown-build-input'],
            ['backend-repo/src/main/resources/mapper/ScanMapper.xml'],
        ):
            with self.subTest(paths=paths):
                scope = classify_paths(paths, mode='main')
                self.assertTrue(scope['integration'])
                self.assertTrue(scope['postgres'])
                self.assertTrue(scope['live'])
                self.assertTrue(scope['integration_frontend'])

    def test_main_push_keeps_other_selected_checks_for_mixed_changes(self):
        scope = classify_paths([
            'frontend-fantastic-admin/src/views/help/index.vue',
            'deploy/windows/install.ps1',
        ], mode='main')
        self.assertTrue(scope['integration'])
        self.assertTrue(scope['windows'])

    def test_main_integration_always_builds_frontend_for_the_embedded_live_flow(self):
        scope = classify_paths(['backend-repo/src/main/java/example/Example.java'], mode='integration')
        self.assertTrue(scope['integration'])
        self.assertTrue(scope['integration_frontend'])

    def test_main_integration_defers_mock_e2e_but_keeps_live_application_checks(self):
        scope = classify_paths(['frontend-fantastic-admin/src/views/login.vue'], mode='integration')
        self.assertTrue(all(scope[key] for key in ('integration', 'build', 'postgres', 'live')))
        self.assertFalse(scope['e2e'])

    def test_release_orchestration_changes_select_full_candidate(self):
        for path in ('.github/workflows/quality-gate.yml',
                     '.github/workflows/windows-release-package.yml',
                     'scripts/ci_gate.py'):
            with self.subTest(path=path):
                self.assertTrue(classify_paths([path])['release'])

    def test_login_image_and_generated_import_types_do_not_trigger_real_identity_checks(self):
        for path in ('frontend-fantastic-admin/src/assets/images/login-banner.png',
                     'frontend-fantastic-admin/src/types/auto-imports.d.ts'):
            scope = classify_paths([path])
            self.assertTrue(scope['frontend'])
            self.assertFalse(scope['integration'])

    def test_packaging_inputs_require_complete_candidate_validation(self):
        for path in ('scripts/build_standalone_jar.py', 'scripts/embed_frontend_in_jar.py',
                     'scripts/release_baseline.py', 'scripts/tests/test_build_standalone_jar.py',
                     'scripts/ci_build_scope.py'):
            with self.subTest(path=path):
                self.assertTrue(classify_paths([path])['release'])

    def test_recovery_has_one_jar_producer_even_with_integration(self):
        restore = 'deploy/windows/restore-database.ps1'
        identity = 'backend-repo/src/main/java/com/weepwood/imgapi/controller/UserController.java'
        for mode in ('pr', 'main', 'draft', 'integration'):
            with self.subTest(mode=mode):
                scope = classify_paths([restore, identity], mode=mode)
                self.assertTrue(scope['integration'] and scope['recovery'])
                self.assertFalse(scope['backend'])
                for job in ('integration', 'recovery'):
                    with self.assertRaises(ValueError):
                        validate_results({'integration': True, 'recovery': True},
                                         {'scope': 'success', 'integration': 'success',
                                          'recovery': 'success', job: 'skipped'})
        isolated = classify_paths([restore])
        self.assertTrue(isolated['backend'] and isolated['recovery'])
        self.assertFalse(isolated['integration'])
        full = classify_paths([restore, identity, 'scripts/ci_gate.py'])
        self.assertTrue(full['release'])
        self.assertFalse(full['backend'] or full['integration'] or full['recovery'])

    def test_recovery_changes_use_windows_rehearsal_but_other_scripts_do_not(self):
        self.assertTrue(classify_paths(['deploy/windows/restore-database.ps1'])['recovery'])
        scope = classify_paths(['deploy/windows/mrr-manager.ps1'])
        self.assertTrue(scope['windows'])
        self.assertFalse(scope['recovery'])

    def test_main_application_changes_verify_the_combined_production_application(self):
        scope = classify_paths(['backend-repo/src/main/java/example/Example.java'], mode='integration')
        self.assertTrue(all(scope[key] for key in ('integration', 'build', 'postgres', 'live')))
        self.assertFalse(scope['frontend'])
        self.assertFalse(scope['backend'])
        self.assertFalse(scope['release'])

    def test_release_control_changes_require_full_dry_run(self):
        self.assertTrue(classify_paths(['.github/workflows/release-on-version-bump.yml'])['release'])

    def test_gate_rejects_failure_cancelled_unexpected_skip_and_missing_job(self):
        for result in ('failure', 'cancelled', 'skipped', None):
            with self.subTest(result=result):
                with self.assertRaises(ValueError):
                    validate_results({'frontend': True}, {'scope': 'success', 'frontend': result})
        with self.assertRaises(ValueError):
            validate_results({'frontend': False}, {'scope': 'failure', 'frontend': 'skipped'})

    def test_shared_maven_setup_selects_full_candidate_and_security_scan(self):
        for path in ('.github/actions/setup-maven/action.yml', 'scripts/tests/test_maven_ci_cache.py'):
            with self.subTest(path=path):
                scope = classify_paths([path])
                self.assertTrue(scope['release'])
                self.assertTrue(scope['security'])
                self.assertTrue(scope['tooling'])

    def test_gate_reports_all_blocking_results_without_allowing_any(self):
        with self.assertRaises(ValueError) as raised:
            validate_results({'frontend': True, 'backend': True, 'security': True, 'docs': False},
                             {'scope': 'success', 'frontend': 'failure', 'backend': 'cancelled', 'docs': 'skipped'})
        message = str(raised.exception)
        self.assertIn("frontend: required=True, result='failure'", message)
        self.assertIn("backend: required=True, result='cancelled'", message)
        self.assertIn('security: required=True, result=None', message)
        self.assertNotIn('docs:', message)

    def test_gate_accepts_only_intentionally_unselected_skips(self):
        validate_results({'frontend': True, 'backend': False},
                         {'scope': 'success', 'frontend': 'success', 'backend': 'skipped'})
        with self.assertRaises(ValueError):
            validate_results({'frontend': 'false'}, {'scope': 'success', 'frontend': 'skipped'})

    def test_cumulative_main_base_ignores_cancelled_failed_and_unrelated_runs(self):
        runs = [
            {'head_sha': 'new', 'conclusion': 'cancelled', 'event': 'push', 'head_branch': 'main'},
            {'head_sha': 'bad', 'conclusion': 'failure', 'event': 'push', 'head_branch': 'main'},
            {'head_sha': 'branch', 'conclusion': 'success', 'event': 'pull_request', 'head_branch': 'feature'},
            {'head_sha': 'verified', 'conclusion': 'success', 'event': 'push', 'head_branch': 'main'},
        ]
        self.assertEqual('verified', successful_base(runs))
        self.assertIsNone(successful_base(runs[:3]))


if __name__ == '__main__':
    unittest.main()
