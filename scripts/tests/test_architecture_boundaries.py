from pathlib import Path
import tempfile
import unittest

from scripts.check_architecture_boundaries import violations

ROOT = Path(__file__).resolve().parents[2]


class ArchitectureBoundaryTest(unittest.TestCase):
    def test_repository_has_no_new_boundary_violations(self):
        self.assertEqual(violations(ROOT), [])

    def test_controllers_need_no_data_access_exceptions(self):
        self.assertEqual(violations(ROOT, {}), [])
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            controllers = root / "backend-repo/src/main/java/com/zjcxph/imgapi/controller"
            controllers.mkdir(parents=True)
            for name, dependency in (
                ("ArchiveExportJobController", "ArchiveExportJobRepository"),
                ("ArchiveExportJobListController", "ArchiveExportJobRepository"),
                ("ArchiveManifestController", "ArchiveManifestRepository.Report"),
                ("DataRelationController", "DataRelationRepository.ScanPage"),
            ):
                path = controllers / f"{name}.java"
                path.write_text(f"class {name} {{ com.zjcxph.imgapi.repository.{dependency} value; }}",
                                encoding="utf-8")
            self.assertEqual(len(violations(root)), 4)

    def test_controller_mapper_import_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "backend-repo/src/main/java/com/zjcxph/imgapi/controller/NewController.java"
            path.parent.mkdir(parents=True)
            path.write_text("import com.zjcxph.imgapi.mapper.*;", encoding="utf-8")
            self.assertTrue(any("NewController" in item for item in violations(root, {})))

    def test_controller_cannot_replace_mapper_with_repository_or_jdbc(self):
        for dependency in ("com.zjcxph.imgapi.repository.SearchRepository",
                           "com.zjcxph.imgapi.repository.ArchiveManifestRepository.Report",
                           "org.springframework.jdbc.core.JdbcTemplate", "javax.sql.DataSource", "java.sql.Connection"):
            with self.subTest(dependency=dependency), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                path = root / "backend-repo/src/main/java/com/zjcxph/imgapi/controller/NewController.java"
                path.parent.mkdir(parents=True)
                path.write_text(f"class NewController {{ {dependency} value; }}", encoding="utf-8")
                self.assertTrue(any("NewController" in item for item in violations(root, {})))

    def test_shared_ui_cannot_import_business_layer(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "frontend-fantastic-admin/src/ui/Example.vue"
            path.parent.mkdir(parents=True)
            path.write_text("import api from '@/api/modules/patients'", encoding="utf-8")
            self.assertTrue(any("Example.vue" in item for item in violations(root, {})))

    def test_removed_legacy_dependency_must_remove_allowance(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertTrue(any("stale" in item for item in violations(Path(directory), {"legacy.java": {"LegacyMapper"}})))

    def test_wildcard_import_does_not_allow_new_mapper_dependency(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            relative = "backend-repo/src/main/java/com/zjcxph/imgapi/controller/LegacyController.java"
            path = root / relative
            path.parent.mkdir(parents=True)
            mappers = path.parent.parent / "mapper"
            mappers.mkdir()
            for name in ("OldMapper", "SearchMapper"):
                (mappers / f"{name}.java").write_text(f"interface {name} {{}}", encoding="utf-8")
            path.write_text("import com.zjcxph.imgapi.mapper.*;\nclass LegacyController { OldMapper old; SearchMapper added; }", encoding="utf-8")
            self.assertTrue(any("controller must" in item for item in violations(root, {relative: {"*", "OldMapper"}})))

    def test_lower_layers_cannot_depend_on_pages(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            src = root / "frontend-fantastic-admin/src"
            for layer, statement in (
                ("api", "const pdf = import('@/views/report/pdf')"),
                ("components", "import Item from '../views/item.vue'"),
                ("utils", "export { helper } from '@/views/search/helper'"),
                ("store", "import '@/views/side-effect'"),
            ):
                (src / layer).mkdir(parents=True)
                (src / layer / "module.ts").write_text(statement, encoding="utf-8")
            (src / "api/demo.test.ts").write_text("import '@/views/demo'", encoding="utf-8")
            (src / "utils/value.ts").write_text("import '@/utils/views/label'", encoding="utf-8")
            self.assertEqual({Path(item.split(":")[0]).parent.name for item in violations(root)},
                             {"api", "components", "utils", "store"})
            self.assertEqual(len(violations(root)), 4)
