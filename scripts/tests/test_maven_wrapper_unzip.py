import hashlib
import http.server
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]


def find_bash():
    if os.name == "nt":
        git = shutil.which("git")
        candidate = Path(git).resolve().parent.parent / "bin" / "bash.exe" if git else None
        return str(candidate) if candidate and candidate.is_file() else None
    return shutil.which("bash")


BASH = find_bash()


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, format, *args):
        pass


@unittest.skipUnless(BASH and shutil.which("jar"), "Bash and the JDK jar tool are required")
class MavenWrapperUnzipTest(unittest.TestCase):
    def bash_path(self, path):
        if os.name != "nt":
            return str(path)
        result = subprocess.run([BASH, "-c", 'cygpath -u "$1"', "mrr-test", str(path)],
                                capture_output=True, text=True, check=True, timeout=15)
        return result.stdout.strip()

    def run_wrapper(self, checksum_valid, include_maven=True):
        with tempfile.TemporaryDirectory(prefix="mrr wrapper ") as folder:
            root = Path(folder)
            project = root / "project"
            (project / ".mvn/wrapper").mkdir(parents=True)
            bin_dir = root / "wrapper bin"
            bin_dir.mkdir()
            shutil.copyfile(ROOT / "backend-repo/mvnw", project / "mvnw")
            shutil.copyfile(ROOT / "backend-repo/scripts/maven-wrapper-unzip.sh", bin_dir / "unzip")
            archive = root / "apache-maven-1.0-bin.zip"
            with ZipFile(archive, "w") as output:
                if include_maven:
                    output.writestr("apache-maven-1.0/bin/mvn", "#!/bin/sh\nprintf 'SYNTHETIC_MAVEN_READY\\n'\n")
                else:
                    output.writestr("apache-maven-1.0/README", "synthetic missing executable")
            digest = hashlib.sha256(archive.read_bytes()).hexdigest() if checksum_valid else "0" * 64
            handler = lambda *args, **kwargs: QuietHandler(*args, directory=str(root), **kwargs)
            with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                try:
                    url = f"http://127.0.0.1:{server.server_port}/{archive.name}"
                    (project / ".mvn/wrapper/maven-wrapper.properties").write_text(
                        f"distributionUrl={url}\ndistributionSha256Sum={digest}\n", encoding="utf-8")
                    command = ('chmod +x "$1/unzip"; export PATH="$1:$PATH"; '
                               'export MAVEN_USER_HOME="$2"; exec bash mvnw -B -ntp --version')
                    result = subprocess.run(
                        [BASH, "-c", command, "mrr-test", self.bash_path(bin_dir), self.bash_path(root / "maven home")],
                        cwd=project, capture_output=True, text=True, errors="replace", timeout=60)
                finally:
                    server.shutdown()
                    thread.join(timeout=5)
            return result

    def test_verified_wrapper_archive_is_extracted_and_executable(self):
        result = self.run_wrapper(checksum_valid=True)
        self.assertEqual(0, result.returncode, result.stderr[-1000:])
        self.assertIn("SYNTHETIC_MAVEN_READY", result.stdout)

    def test_verified_archive_without_maven_executable_is_rejected(self):
        result = self.run_wrapper(checksum_valid=True, include_maven=False)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("failed to unzip", result.stderr)
        self.assertNotIn("SYNTHETIC_MAVEN_READY", result.stdout)

    def test_wrong_checksum_is_rejected_before_maven_runs(self):
        result = self.run_wrapper(checksum_valid=False)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Failed to validate Maven distribution SHA-256", result.stderr)
        self.assertNotIn("SYNTHETIC_MAVEN_READY", result.stdout)


if __name__ == "__main__":
    unittest.main()