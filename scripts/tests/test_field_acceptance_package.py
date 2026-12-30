import json
import tempfile
import unittest
from pathlib import Path
import importlib.util


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/build_field_acceptance_package.py"
spec = importlib.util.spec_from_file_location("mrr_field_acceptance_package", SCRIPT)
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class FieldAcceptancePackageTest(unittest.TestCase):
    def test_package_has_manifest_and_only_declared_redacted_files(self):
        with tempfile.TemporaryDirectory() as temporary:
            package_dir, archive = builder.build(Path(temporary))
            self.assertTrue(archive.is_file())
            manifest = json.loads((package_dir / "MANIFEST.json").read_text(encoding="utf-8"))
            listed = {entry["path"] for entry in manifest["files"]}
            actual = {path.relative_to(package_dir).as_posix() for path in package_dir.rglob("*") if path.is_file()}
            self.assertEqual(actual, listed | {"MANIFEST.json"})
            self.assertIn("README.md", listed)
            self.assertIn("scripts/his_integration_probe.py", listed)
            self.assertNotIn(".env", "\n".join(sorted(actual)))
            self.assertNotIn("password", "\n".join(sorted(actual)).lower())
            self.assertNotIn("patient", "\n".join(sorted(actual)).lower())
            self.assertIn("PENDING", (package_dir / "README.md").read_text(encoding="utf-8"))

    def test_manifest_hashes_match_copied_files(self):
        with tempfile.TemporaryDirectory() as temporary:
            package_dir, _ = builder.build(Path(temporary))
            manifest = json.loads((package_dir / "MANIFEST.json").read_text(encoding="utf-8"))
            for entry in manifest["files"]:
                path = package_dir / entry["path"]
                self.assertEqual(entry["sha256"], builder.sha256(path))


if __name__ == "__main__":
    unittest.main()
