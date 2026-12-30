"""The single-file GUI travels inside every complete Windows release."""
from pathlib import Path
import unittest

from scripts.ci_gate import classify_paths
from scripts.release_candidate import expected_names

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github/workflows"


def expanded_workflow(name):
    text = (WORKFLOWS / f"{name}.yml").read_text(encoding="utf-8")
    if name == "windows-release-package":
        command = "run: bash scripts/ci_verify_application.sh"
        if text.count(command) != 1:
            raise AssertionError("expected one release build driver")
        text = text.replace(command, (ROOT / "scripts/ci_verify_application.sh").read_text(encoding="utf-8"))
    return text


class NativeManagerContracts(unittest.TestCase):
    def test_packaged_and_checked_before_publishing(self):
        workflow = expanded_workflow("windows-release-package")
        build = workflow.index("go run build.go ../../build/windows-manager/MRR-Manager.exe")
        self.assertIn('MRR_MANAGER_RELEASE="${PRODUCT_VERSION}@${SOURCE_SHA}"', workflow)
        copy = workflow.index("cp build/windows-manager/MRR-Manager.exe")
        digest = workflow.index("find backend frontend docs deploy runtime MRR-Manager.exe")
        archive = workflow.index("zip -qr")
        inspect = workflow.index("'^TestReleaseArchive$'")
        bind = workflow.index("scripts.release_candidate manifest")
        self.assertEqual([build, copy, digest, archive, inspect, bind],
                         sorted((build, copy, digest, archive, inspect, bind)))
        self.assertIn('export MRR_MANAGER_TEST_EXE="$PWD/build/windows-manager/MRR-Manager.exe"', workflow)
        self.assertIn('export MRR_MANAGER_TEST_ZIP="$PWD/build/release-assets/MRR-v${PRODUCT_VERSION}.zip"', workflow)
        self.assertEqual(expected_names("1.2.3"), {"MRR-v1.2.3.zip", "MRR-v1.2.3-standalone.jar",
                                                   "MRR-v1.2.3-standalone.jar.sha256"})

    def test_cached_pg16_is_exact_and_preparation_is_never_skipped(self):
        for name in ("quality-gate", "windows-release-package"):
            with self.subTest(workflow=name):
                text = expanded_workflow(name)
                start = text.index("path: deploy/windows-manager/build/pg16.zip")
                prepare = text.index("go run build.go --prepare-postgres")
                self.assertLess(start, prepare)
                self.assertIn("internal/pgdist/pin.go", text[start:prepare])
                self.assertIn("windows-manager/build.go", text[start:prepare])
                self.assertNotIn("restore-keys:", text[start:prepare])
                self.assertNotIn("cache-hit", text[start:prepare])

    def test_binary_transfer_keeps_integrity_gates(self):
        text = (WORKFLOWS / "windows-release-package.yml").read_text(encoding="utf-8")
        archive = text.index("zip -qr -n MRR-Manager.exe:.jar:.woff2:.png:.br:.gz -1 ")
        self.assertLess(text.index("sha256sum -c SHA256SUMS"), archive)
        self.assertLess(archive, text.index("'^TestReleaseArchive$'"))
        for step in text.split("uses: actions/upload-artifact@")[1:]:
            block = step.split("\n      - ", 1)[0]
            binary = "env.BACKEND_JAR" in block or "build/release-assets" in block
            self.assertEqual("compression-level: 0" in block, binary)

    def test_wails_is_the_only_manager_window(self):
        directory = ROOT / "deploy/windows-manager"
        for legacy in ("ui_windows.go", "form_windows.go", "win32_windows.go", "preview/go.mod"):
            self.assertFalse((directory / legacy).exists(), legacy)
        self.assertIn("desktop,production,wv2runtime.error", (directory / "build.go").read_text(encoding="utf-8"))
        self.assertIn("web/windows", (directory / "desktop_windows.go").read_text(encoding="utf-8"))
        self.assertNotIn("d.connect(", (directory / "desktop_darwin.go").read_text(encoding="utf-8"))
        for name in ("quality-gate", "windows-release-package"):
            text = expanded_workflow(name)
            start = text.index("deploy/windows-manager/go.sum")
            self.assertLess(text.index("npm ci --ignore-scripts", start), text.index("npm run build", start))
            self.assertLess(text.index("npm run build", start), text.index("go run build.go", start))

    def test_webview2_is_pinned_before_each_build(self):
        for name in ("quality-gate", "windows-release-package"):
            text = expanded_workflow(name)
            self.assertIn("hashFiles('deploy/windows-manager/internal/webview2/pin.go')", text)
            fetch = text.index("go run build.go --prepare-webview2")
            self.assertLess(fetch, text.index("go run build.go", fetch + 1))
        quality = (WORKFLOWS / "quality-gate.yml").read_text(encoding="utf-8")
        self.assertIn("Get-AuthenticodeSignature", quality)
        self.assertIn("CN=Microsoft Corporation", quality)
        self.assertIn("TestWindowsOfflineStaging", quality)
        self.assertTrue(classify_paths(["deploy/windows-manager/internal/webview2/pin.go"])["windows"])
        manager = ROOT / "deploy/windows-manager"
        entry = (manager / "main.go").read_text(encoding="utf-8")
        self.assertLess(entry.index("beforeWindow(d.smoke)"), entry.index("wails.Run(app)"))
        boot = (manager / "bootstrap_windows.go").read_text(encoding="utf-8")
        self.assertNotIn("net/http", boot)
        self.assertIn("WTD_CACHE_ONLY_URL_RETRIEVAL", boot)
        self.assertLess(boot.index("webview2.Verify(locked)"), boot.index("verifyTrust(path)"))
        self.assertLess(boot.index("verifyTrust(path)"), boot.index('exec.Command(path, "/silent", "/install")'))

    def test_native_tests_and_complete_candidate_smoke(self):
        for mode in ("main", "integration", "draft", "pr"):
            with self.subTest(mode=mode):
                self.assertTrue(classify_paths(["deploy/windows-manager/install.go"], mode)["windows"])
        self.assertTrue(classify_paths(["deploy/windows-manager/ui/App.vue",
                                        ".github/workflows/windows-release-package.yml"])["windows"])
        quality = (WORKFLOWS / "quality-gate.yml").read_text(encoding="utf-8")
        self.assertIn("working-directory: deploy/windows-manager", quality)
        self.assertIn("'--self-test'", quality)
        recovery = (WORKFLOWS / "windows-database-recovery.yml").read_text(encoding="utf-8")
        self.assertLess(recovery.index("scripts.release_candidate"), recovery.index("GetEntry('MRR-Manager.exe')"))
        self.assertIn("if: inputs.candidate_complete && inputs.candidate_artifact != ''", recovery)
        self.assertIn("'--self-test'", recovery)
        self.assertIn("WaitForExit(30000)", recovery)
