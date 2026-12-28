from pathlib import Path
import tempfile
import unittest

from scripts.check_engineering_docs import validate


class EngineeringDocsTest(unittest.TestCase):
    def test_detects_stale_explicit_version_and_branch(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "VERSION").write_text("1.2.3", encoding="utf-8")
            (root / "README.md").write_text("当前值为 **0.1.0**", encoding="utf-8")
            (root / "frontend-fantastic-admin").mkdir()
            (root / "frontend-fantastic-admin/ENGINEERING.md").write_text("git checkout dev", encoding="utf-8")
            problems = validate(root)
            self.assertTrue(any("README" in p for p in problems))
            self.assertTrue(any("ENGINEERING" in p for p in problems))

    def test_detects_node_requirement_drift(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "VERSION").write_text("1.2.3", encoding="utf-8")
            (root / "README.md").write_text("Node.js：`^20.19.0 || >=22.12.0`", encoding="utf-8")
            (root / "frontend-fantastic-admin").mkdir()
            (root / "frontend-fantastic-admin/package.json").write_text(
                '{"engines":{"node":"^24.15.0 || >=26.0.0"}}', encoding="utf-8")
            self.assertTrue(any("Node" in p for p in validate(root)))

    def test_skill_routes_resolve_from_skill_and_reject_frozen_task_lists(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "VERSION").write_text("1.2.4", encoding="utf-8")
            (root / "README.md").touch()
            (root / "ROADMAP.md").touch()
            index = root / "docs/product/AI-DEVELOPMENT.md"
            index.parent.mkdir(parents=True)
            index.write_text("[示例](../../.agents/skills/example/SKILL.md)", encoding="utf-8")
            skill = root / ".agents/skills/example/SKILL.md"
            skill.parent.mkdir(parents=True)
            frozen = root / "docs/product/ROADMAP.md"
            frozen.touch()
            skill.write_text("读取 docs/product/ROADMAP.md 和 [说明](missing.md)", encoding="utf-8")
            problems = validate(root)
            self.assertTrue(any("docs/product/ROADMAP.md" in p for p in problems))
            self.assertTrue(any("missing.md" in p for p in problems))
            self.assertTrue(any("frontmatter" in p for p in problems))
            header = "---\nname: example\ndescription: example task\n---\n"
            skill.write_text(header + "[任务](../../../ROADMAP.md) [外部](https://example.org)", encoding="utf-8")
            self.assertEqual([], validate(root))

    def test_skill_identity_and_route_must_agree_with_directory(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "VERSION").write_text("1.2.3", encoding="utf-8")
            (root / "README.md").touch()
            index = root / "docs/product/AI-DEVELOPMENT.md"
            index.parent.mkdir(parents=True)
            index.touch()
            path = root / ".agents/skills/search/SKILL.md"
            path.parent.mkdir(parents=True)
            path.write_text("---\nname: search\ndescription: 查询档案\n---\n说明", encoding="utf-8")
            self.assertTrue(any("unlisted" in p for p in validate(root)))
            index.write_text("[检索](../../.agents/skills/search/SKILL.md)", encoding="utf-8")
            self.assertEqual(validate(root), [])
            for change in ("name: another", "name: search\nname: another", "name: search-"):
                path.write_text(f"---\n{change}\ndescription: 查询档案\n---\n说明", encoding="utf-8")
                self.assertTrue(validate(root))
            path.write_text('---\nname: search\ndescription: ""\n---\n说明', encoding="utf-8")
            self.assertTrue(validate(root))

    def test_detects_stale_release_note_link_and_feature_branch_recipe(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "VERSION").write_text("1.2.4", encoding="utf-8")
            (root / "release-notes").mkdir()
            (root / "release-notes/1.2.3.md").touch()
            (root / "README.md").write_text("[说明](release-notes/1.2.3.md)", encoding="utf-8")
            guide = root / "frontend-fantastic-admin/ENGINEERING.md"
            guide.parent.mkdir()
            guide.write_text("git switch -c codex/my-feature origin/main", encoding="utf-8")
            problems = validate(root)
            self.assertTrue(any("1.2.3" in p for p in problems))
            self.assertTrue(any("ENGINEERING.md" in p for p in problems))
