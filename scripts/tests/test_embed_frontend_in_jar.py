import tempfile
import unittest
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

from scripts.embed_frontend_in_jar import (
    embed_frontend,
    embed_site,
    verify_frontend,
    verify_site,
)


ROOT = Path(__file__).resolve().parents[2]


class EmbedFrontendInJarTest(unittest.TestCase):

    def test_embeds_vite_distribution_into_spring_boot_classes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            jar = root / "app.jar"
            dist = root / "dist"
            (dist / "assets").mkdir(parents=True)
            (dist / "index.html").write_text("<html><body>MRR</body></html>", encoding="utf-8")
            (dist / "assets/app-123.js").write_text("console.log('mrr')", encoding="utf-8")
            (dist / "favicon.ico").write_bytes(b"ico")
            with ZipFile(jar, "w") as archive:
                archive.writestr("BOOT-INF/classes/application.properties", "server.port=18045")
                archive.writestr(
                    "BOOT-INF/lib/dependency.jar",
                    b"nested-jar",
                    compress_type=ZIP_STORED,
                )

            embedded_count = embed_frontend(jar, dist)
            static_count, asset_count = verify_frontend(jar)

            self.assertEqual(embedded_count, 3)
            self.assertEqual(static_count, 3)
            self.assertEqual(asset_count, 1)
            with ZipFile(jar) as archive:
                self.assertIn("BOOT-INF/classes/static/index.html", archive.namelist())
                self.assertIn("BOOT-INF/classes/static/assets/app-123.js", archive.namelist())
                self.assertEqual(
                    archive.read("BOOT-INF/classes/application.properties"),
                    b"server.port=18045",
                )
                self.assertEqual(
                    archive.getinfo("BOOT-INF/lib/dependency.jar").compress_type,
                    ZIP_STORED,
                )

    def test_precompressed_resources_preserve_bytes_and_text_still_uses_deflate(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            jar = root / "app.jar"
            dist = root / "dist"
            assets = dist / "assets"
            assets.mkdir(parents=True)
            (dist / "index.html").write_text("<html><body>MRR</body></html>", encoding="utf-8")
            with ZipFile(jar, "w") as archive:
                archive.writestr("BOOT-INF/classes/application.properties", "server.port=18045")
            formats = {"app.js.gz": ZIP_STORED, "app.css.br": ZIP_STORED, "font.WOFF2": ZIP_STORED,
                       "app.js": ZIP_DEFLATED, "font.woff2.css": ZIP_DEFLATED}
            for name in formats:
                (assets / name).write_bytes(b"fixture-" + name.encode())
            embed_frontend(jar, dist)
            with ZipFile(jar) as archive:
                self.assertIsNone(archive.testzip())
                for name, compression in formats.items():
                    member = "BOOT-INF/classes/static/assets/" + name
                    self.assertEqual(archive.read(member), (assets / name).read_bytes())
                    self.assertEqual(archive.getinfo(member).compress_type, compression)

    def test_replaces_existing_static_resources_without_duplicate_entries(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            jar = root / "app.jar"
            dist = root / "dist"
            (dist / "assets").mkdir(parents=True)
            (dist / "index.html").write_text("<html>new frontend</html>", encoding="utf-8")
            (dist / "assets/new.js").write_text("new", encoding="utf-8")
            with ZipFile(jar, "w") as archive:
                archive.writestr("BOOT-INF/classes/static/index.html", "<html>old frontend</html>")
                archive.writestr("BOOT-INF/classes/static/assets/old.js", "old")
                archive.writestr("BOOT-INF/classes/application.properties", "keep=true")

            embed_frontend(jar, dist)

            with ZipFile(jar) as archive:
                names = archive.namelist()
                self.assertEqual(names.count("BOOT-INF/classes/static/index.html"), 1)
                self.assertNotIn("BOOT-INF/classes/static/assets/old.js", names)
                self.assertIn("BOOT-INF/classes/static/assets/new.js", names)
                self.assertEqual(
                    archive.read("BOOT-INF/classes/static/index.html"),
                    b"<html>new frontend</html>",
                )
                self.assertEqual(
                    archive.read("BOOT-INF/classes/application.properties"),
                    b"keep=true",
                )

    def test_rejects_distribution_without_assets(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            jar = root / "app.jar"
            dist = root / "dist"
            dist.mkdir()
            (dist / "index.html").write_text("<html></html>", encoding="utf-8")
            with ZipFile(jar, "w"):
                pass

            with self.assertRaisesRegex(ValueError, "no generated assets"):
                embed_frontend(jar, dist)

    def test_reembedding_replaces_previous_frontend(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            jar = root / "app.jar"
            dist = root / "dist"
            (dist / "assets").mkdir(parents=True)
            (dist / "index.html").write_text("<html>first</html>", encoding="utf-8")
            (dist / "assets/app.js").write_text("first", encoding="utf-8")
            with ZipFile(jar, "w") as archive:
                archive.writestr("BOOT-INF/classes/application.properties", "keep=true")

            embed_frontend(jar, dist)
            (dist / "index.html").write_text("<html>second</html>", encoding="utf-8")
            (dist / "assets/app.js").write_text("second", encoding="utf-8")
            embed_frontend(jar, dist)

            with ZipFile(jar) as archive:
                self.assertEqual(
                    archive.namelist().count("BOOT-INF/classes/static/index.html"),
                    1,
                )
                self.assertEqual(
                    archive.read("BOOT-INF/classes/static/index.html"),
                    b"<html>second</html>",
                )
                self.assertEqual(
                    archive.read("BOOT-INF/classes/static/assets/app.js"),
                    b"second",
                )

    def test_embeds_user_and_internal_docs_without_removing_frontend(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            jar = root / "app.jar"
            frontend = root / "frontend"
            user_docs = root / "user-docs"
            internal_docs = root / "internal-docs"

            for dist, title, asset in (
                (frontend, "frontend", "frontend.js"),
                (user_docs, "user docs", "user.js"),
                (internal_docs, "internal docs", "internal.js"),
            ):
                (dist / "assets").mkdir(parents=True)
                (dist / "index.html").write_text(f"<html>{title}</html>", encoding="utf-8")
                (dist / "assets" / asset).write_text(title, encoding="utf-8")

            with ZipFile(jar, "w") as archive:
                archive.writestr("BOOT-INF/classes/application.properties", "keep=true")

            embed_frontend(jar, frontend)
            embed_site(jar, user_docs, "docs")
            embed_site(jar, internal_docs, "docs/internal")

            verify_frontend(jar)
            verify_site(jar, "docs")
            verify_site(jar, "docs/internal")

            with ZipFile(jar) as archive:
                names = archive.namelist()
                self.assertIn("BOOT-INF/classes/static/index.html", names)
                self.assertIn("BOOT-INF/classes/static/docs/index.html", names)
                self.assertIn("BOOT-INF/classes/static/docs/internal/index.html", names)
                self.assertIn("BOOT-INF/classes/static/assets/frontend.js", names)
                self.assertIn("BOOT-INF/classes/static/docs/assets/user.js", names)
                self.assertIn("BOOT-INF/classes/static/docs/internal/assets/internal.js", names)

            (internal_docs / "index.html").write_text("<html>updated internal docs</html>", encoding="utf-8")
            embed_site(jar, internal_docs, "/docs/internal/")

            with ZipFile(jar) as archive:
                self.assertEqual(
                    archive.read("BOOT-INF/classes/static/docs/index.html"),
                    b"<html>user docs</html>",
                )
                self.assertEqual(
                    archive.read("BOOT-INF/classes/static/docs/internal/index.html"),
                    b"<html>updated internal docs</html>",
                )

    def test_rejects_unsafe_mount_path(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            jar = root / "app.jar"
            dist = root / "dist"
            (dist / "assets").mkdir(parents=True)
            (dist / "index.html").write_text("<html>docs</html>", encoding="utf-8")
            (dist / "assets/app.js").write_text("docs", encoding="utf-8")
            with ZipFile(jar, "w"):
                pass

            with self.assertRaisesRegex(ValueError, "Invalid static site mount path"):
                embed_site(jar, dist, "docs/../internal")

    def test_docker_build_replaces_static_before_maven_package(self):
        dockerfile = (ROOT / "backend-repo/Dockerfile").read_text(encoding="utf-8")

        remove_index = dockerfile.index("rm -rf src/main/resources/static")
        copy_index = dockerfile.index("cp -a /workspace/frontend-dist/. src/main/resources/static/")
        package_index = dockerfile.index("bash mvnw -q -B -ntp -Dmaven.gitcommitid.skip=true -Dlocal.config.exclude=true -DskipTests package")

        self.assertLess(remove_index, copy_index)
        self.assertLess(copy_index, package_index)
        self.assertNotIn("jar uf", dockerfile)
        self.assertIn("grep -c '^BOOT-INF/classes/static/index.html$'", dockerfile)


if __name__ == "__main__":
    unittest.main()
