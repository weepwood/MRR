"""The single-file GUI travels inside every complete Windows release."""
from pathlib import Path
import unittest

from scripts.ci_gate import classify_paths
from scripts.release_candidate import expected_names

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github/workflows"


class NativeManagerContracts(unittest.TestCase):
    def test_packaged_and_checked_before_publishing(self):
        workflow = (WORKFLOWS / "windows-release-package.yml").read_text(encoding="utf-8")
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

    def test_native_tests_and_complete_candidate_smoke(self):
        for mode in ("main", "integration", "draft", "pr"):
            with self.subTest(mode=mode):
                self.assertTrue(classify_paths(["deploy/windows-manager/install.go"], mode)["windows"])
        self.assertTrue(classify_paths(["deploy/windows-manager/form_windows.go",
                                        ".github/workflows/windows-release-package.yml"])["windows"])
        quality = (WORKFLOWS / "quality-gate.yml").read_text(encoding="utf-8")
        self.assertIn("working-directory: deploy/windows-manager", quality)
        self.assertIn("'--self-test'", quality)
        recovery = (WORKFLOWS / "windows-database-recovery.yml").read_text(encoding="utf-8")
        self.assertLess(recovery.index("scripts.release_candidate"), recovery.index("GetEntry('MRR-Manager.exe')"))
        self.assertIn("if: inputs.candidate_complete && inputs.candidate_artifact != ''", recovery)
        self.assertIn("'--self-test'", recovery)
        self.assertIn("WaitForExit(30000)", recovery)
