"""Run real browser -> application -> disposable PostgreSQL 16, never an external DB."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import secrets
import re
import shutil
import socket
import signal
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread

try:
    from .embed_frontend_in_jar import verify_frontend
    from .local_cache import cache_environment
except ImportError:  # Support the existing direct script entry point.
    from embed_frontend_in_jar import verify_frontend
    from local_cache import cache_environment

ROOT = Path(__file__).resolve().parents[1]

# OpenAPI 规格与 Swagger UI 由后端直接提供，不属于 /api/**，必须单独校验访问会话。
# 安全审计 H1 的缺陷正是“拦截器存在却未被真正调用”，只有对真实进程发请求才能守住。
DOCUMENTATION_PATHS = (
    "/v3/api-docs",
    "/v3/api-docs.yaml",
    "/v3/api-docs/swagger-config",
    "/swagger-ui/index.html",
)


def assert_documentation_requires_session(base_url: str) -> None:
    """断言未携带文档会话的匿名请求无法读取接口规格与 Swagger UI。"""
    for path in DOCUMENTATION_PATHS:
        request = urllib.request.Request(base_url + path, headers={"Accept": "*/*"})
        try:
            with urllib.request.urlopen(request, timeout=5) as response:
                raise RuntimeError(
                    f"Documentation endpoint {path} is publicly reachable with HTTP {response.status}."
                )
        except urllib.error.HTTPError as error:
            if error.code != 401:
                raise RuntimeError(
                    f"Documentation endpoint {path} answered HTTP {error.code} instead of 401."
                ) from None
            body = error.read().decode("utf-8", errors="replace").replace(" ", "")
            if '"code":401' not in body:
                raise RuntimeError(
                    f"Documentation endpoint {path} did not return the documentation-session error body."
                ) from None


class SyntheticImageSource(BaseHTTPRequestHandler):
    def do_HEAD(self):
        self.send_response(200)
        self.end_headers()

    def log_message(self, *args):
        pass


def isolated_environment() -> dict[str, str]:
    allowed = {"PATH", "SystemRoot", "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "TEMP", "TMP",
               "HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "JAVA_HOME", "CI",
               "PLAYWRIGHT_BROWSERS_PATH", "LANG", "ProgramFiles", "ProgramFiles(x86)",
               "ProgramW6432", "ProgramData", "PROGRAMDATA", "PROGRAMFILES", "PROGRAMFILES(X86)", "PROGRAMW6432"}
    return {key: value for key, value in os.environ.items() if key in allowed} | cache_environment()


def stop_process(process: subprocess.Popen | None) -> None:
    if process is not None and process.poll() is None:
        if os.name == "nt" and isinstance(process.pid, int):
            subprocess.run(["taskkill", "/PID", str(process.pid), "/T", "/F"],
                           capture_output=True, timeout=15,
                           creationflags=subprocess.CREATE_NO_WINDOW)
        if os.name != "nt" and isinstance(process.pid, int):
            os.killpg(process.pid, signal.SIGTERM)
        else:
            process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            if os.name != "nt" and isinstance(process.pid, int):
                os.killpg(process.pid, signal.SIGKILL)
            else:
                process.kill()
            process.wait(timeout=15)


def docker_command(args: list[str], env: dict[str, str], sql: str | None = None) -> str:
    hidden = {"creationflags": subprocess.CREATE_NO_WINDOW} if os.name == "nt" else {}
    try:
        completed = subprocess.run(["docker", *args], input=sql, text=True, encoding="utf-8",
                                   capture_output=True, env=env, timeout=90, **hidden)
    except (subprocess.TimeoutExpired, OSError):
        raise RuntimeError("Disposable PostgreSQL command timed out or could not start.") from None
    if completed.returncode:
        raise RuntimeError("Disposable PostgreSQL command failed.")
    return completed.stdout.strip()


def cleanup_resources(actions) -> None:
    failed = False
    for action in actions:
        try:
            action()
        except Exception:
            failed = True
    if failed:
        raise RuntimeError("Live E2E cleanup failed; inspect owned test resources locally.") from None


def free_port() -> int:
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


class NativePostgres:
    """A new, invocation-owned PostgreSQL 16 cluster, never an external database."""

    def __init__(self, binaries: Path, temporary: Path, env: dict[str, str], password: str):
        if os.name != "posix":
            raise ValueError("Native PostgreSQL qualification currently requires POSIX.")
        self.binaries = binaries.resolve(strict=True)
        self.directory = temporary / "native-postgres"
        self.directory.mkdir(mode=0o700)
        self.data = self.directory / "data"
        self.env = env
        self.password = password
        self.port = free_port()
        version = self.command("initdb", "--version")
        if not re.search(r"PostgreSQL\) 16(?:\.|\s|$)", version):
            raise ValueError("Native qualification requires PostgreSQL 16.")

    def command(self, name: str, *args: str, sql: str | None = None,
                authenticated: bool = False) -> str:
        env = self.env | ({"PGPASSWORD": self.password} if authenticated else {})
        try:
            result = subprocess.run([str(self.binaries / name), *args],
                                    input=sql, text=True, encoding="utf-8",
                                    capture_output=True, env=env, timeout=90)
        except (OSError, subprocess.TimeoutExpired):
            raise RuntimeError(f"Native PostgreSQL {name} could not complete.") from None
        if result.returncode:
            raise RuntimeError(f"Native PostgreSQL {name} failed.")
        return result.stdout.strip()

    def start(self) -> int:
        password_file = self.directory / "password"
        # Exclusive creation with restricted permissions, removed even if initdb fails.
        fd = os.open(password_file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as stream:
                stream.write(self.password + "\n")
            self.command("initdb", "-D", str(self.data), "-U", "postgres",
                         "--auth-local=scram-sha-256", "--auth-host=scram-sha-256",
                         "--no-locale", "--pwfile", str(password_file))
        finally:
            password_file.unlink(missing_ok=True)
        # All clients use authenticated TCP; do not create a Unix socket (path
        # length limits on macOS also make long isolated workspaces unreliable).
        options = f"-h 127.0.0.1 -p {self.port} -c unix_socket_directories=''"
        self.command("pg_ctl", "-D", str(self.data), "-l", str(self.directory / "server.log"),
                     "-o", options, "-w", "start")
        self.command("createdb", "-h", "127.0.0.1", "-p", str(self.port),
                     "-U", "postgres", "mrr_e2e", authenticated=True)
        return self.port

    def psql(self, *args: str, sql: str | None = None) -> str:
        return self.command("psql", "-X", "-h", "127.0.0.1", "-p", str(self.port),
                            "-U", "postgres", "-d", "mrr_e2e", "-v", "ON_ERROR_STOP=1",
                            *args, sql=sql, authenticated=True)

    def close(self) -> None:
        # Even a partial start may have created the PID file; only our data dir is eligible.
        if (self.data / "postmaster.pid").exists():
            self.command("pg_ctl", "-D", str(self.data), "-m", "fast", "-w", "stop")


def run(jar: Path, embedded: bool = False, native_pg_bin: Path | None = None) -> None:
    if not jar.is_file():
        raise ValueError("Build the backend executable JAR first (--jar).")
    if embedded:
        verify_frontend(jar)
    env = isolated_environment()
    java = str(Path(env["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")) if env.get("JAVA_HOME") else "java"
    node = shutil.which("node", path=env.get("PATH"))
    if not node:
        raise ValueError("Node.js is required.")
    frontend = ROOT / "frontend-fantastic-admin"
    backend_port = free_port()
    web_port = backend_port if embedded else free_port()
    while not embedded and web_port == backend_port:
        web_port = free_port()
    container = "mrr-live-e2e-" + secrets.token_hex(8)
    password = secrets.token_hex(24)
    backend = browser = vite = None
    hidden = {"creationflags": subprocess.CREATE_NO_WINDOW} if os.name == "nt" else {"start_new_session": True}

    def docker(*args: str, sql: str | None = None) -> str:
        return docker_command(list(args), env | {"POSTGRES_PASSWORD": password}, sql)

    with tempfile.TemporaryDirectory(prefix="mrr-live-e2e-", dir=env.get("TMPDIR")) as directory:
        temporary = Path(directory)
        native = NativePostgres(native_pg_bin, temporary, env, password) if native_pg_bin else None
        image_source = ThreadingHTTPServer(("127.0.0.1", 0), SyntheticImageSource)
        Thread(target=image_source.serve_forever, daemon=True).start()
        try:
            if native:
                db_port = native.start()
            else:
                docker("run", "--detach", "--name", container, "--label", "mrr.test=live-e2e",
                       "-p", "127.0.0.1::5432", "-e", "POSTGRES_PASSWORD",
                       "-e", "POSTGRES_DB=mrr_e2e", "postgres:16-alpine")
                mapping = docker("port", container, "5432/tcp")
                db_port = int(mapping.rsplit(":", 1)[1])
                deadline = time.monotonic() + 60
                while True:
                    try:
                        docker("exec", container, "pg_isready", "-U", "postgres", "-d", "mrr_e2e")
                        break
                    except RuntimeError:
                        if time.monotonic() > deadline:
                            raise
                        time.sleep(1)
            image_root = temporary / "images"
            image_root.mkdir()
            (image_root / "synthetic.jpg").write_bytes(b"synthetic-zip-image")
            app_env = env | {
                "IMAGE_BASE_PATH": str(image_root),
                "SPRING_DATASOURCE_URL": f"jdbc:postgresql://127.0.0.1:{db_port}/mrr_e2e?currentSchema=app",
                "SPRING_DATASOURCE_USERNAME": "postgres", "SPRING_DATASOURCE_PASSWORD": password,
                "JWT_SECRET_KEY": secrets.token_hex(32), "AES_SECRET_KEY": secrets.token_hex(16),
                "MRR_AUDIT_HMAC_KEY": secrets.token_hex(32), "APP_STATUS_ENABLED": "false",
                "APP_LOG_RETENTION_ENABLED": "false", "SERVER_PORT": str(backend_port),
                "MANAGEMENT_SERVER_PORT": "0", "SERVER_ADDRESS": "127.0.0.1",
                "ARCHIVE_EXPORT_TEMP_DIRECTORY": str(temporary / "exports"),
                "IMAGE_SERVER_URL_DEFAULT": f"http://127.0.0.1:{image_source.server_port}",
            }
            with (temporary / "backend.log").open("w", encoding="utf-8") as log:
                backend = subprocess.Popen([java, "-jar", str(jar.resolve()),
                                            "--spring.config.location=classpath:/application.properties"],
                                           cwd=temporary, env=app_env, stdout=log, stderr=subprocess.STDOUT, **hidden)
                deadline = time.monotonic() + 150
                url = f"http://127.0.0.1:{backend_port}"
                while True:
                    if backend.poll() is not None:
                        raise RuntimeError("Test backend exited before readiness.")
                    try:
                        urllib.request.urlopen(url + "/api/v1/auth/me", timeout=2).close()
                    except urllib.error.HTTPError as error:
                        if error.code == 401:
                            break
                    except (OSError, urllib.error.URLError):
                        pass
                    if time.monotonic() > deadline:
                        raise RuntimeError("Test backend readiness timed out.")
                    time.sleep(1)

                assert_documentation_requires_session(url)
                # These fixtures exist only after Flyway in our newly created database.
                sql = f"""CREATE EXTENSION IF NOT EXISTS pgcrypto;
INSERT INTO app.mr_scan (bah,brxh,filename,folder,uploadflag,pages,source_type,source_ref)
VALUES ('7654300','7654300','synthetic.jpg','synthetic',1,1,'LOCAL','synthetic.jpg');
INSERT INTO app.mr_statistics (bah,sjh,date,dischargedate,type,pages)
VALUES ('741292','741292','2024.2.29','2024/2/28','legacy-replay',7),
       ('741293',NULL,'2024.2.29','2024-2-28','legacy-replay',8);
INSERT INTO app.mr_auth_role (code,name,permissions)
VALUES ('E2E_ZIP','Synthetic download','record:read,record:download'),
       ('E2E_AUDIT','Synthetic audit','log:read'),
       ('E2E_SETTINGS','Synthetic settings','system:read,system:manage,record:read'),
       ('E2E_SETTINGS_READ','Synthetic settings reader','system:read'),
       ('E2E_VIEW','Synthetic view','record:read');
INSERT INTO app.mr_auth_user (username, display_name, password_hash, role_code, status)
VALUES ('e2e_zip', 'Synthetic download', public.crypt('{password}', public.gen_salt('bf', 12)), 'E2E_ZIP', 'active'),
       ('e2e_auditor', 'Synthetic audit', public.crypt('{password}', public.gen_salt('bf', 12)), 'E2E_AUDIT', 'active'),
       ('e2e_settings', 'Synthetic settings', public.crypt('{password}', public.gen_salt('bf', 12)), 'E2E_SETTINGS', 'active'),
       ('e2e_observer', 'Synthetic observer', public.crypt('{password}', public.gen_salt('bf', 12)), 'E2E_SETTINGS_READ', 'active'),
       ('e2e_view', 'Synthetic view', public.crypt('{password}', public.gen_salt('bf', 12)), 'E2E_VIEW', 'active'),
       ('e2e_editor', 'Synthetic Editor', public.crypt('{password}', public.gen_salt('bf', 12)), 'DOCTOR', 'active'),
       ('e2e_reader', 'Synthetic Reader', public.crypt('{password}', public.gen_salt('bf', 12)), 'READER', 'active');
"""
                if native:
                    native.psql(sql=sql)
                else:
                    docker("exec", "-i", container, "psql", "-U", "postgres", "-d", "mrr_e2e", "-v", "ON_ERROR_STOP=1", sql=sql)
                test_env = env | {"MRR_LIVE_MANAGED": "1", "MRR_LIVE_API_URL": url,
                                  "MRR_LIVE_WEB_PORT": str(web_port), "MRR_LIVE_PASSWORD": password,
                                  "MRR_LIVE_API_PREFIX": "" if embedded else "/proxy",
                                  "MRR_LIVE_RESULTS_DIR": str(temporary / "browser-results"),
                                  "BROWSER": "none", "VITE_BUILD_MOCK": "false", "VITE_APP_DEMO_MODE": "false",
                                  "VITE_APP_API_BASEURL": url, "VITE_OPEN_PROXY": "true"}
                # Own Vite directly: Playwright's detached webServer process would be
                # outside the CLI process group on Linux during a forced timeout.
                if not embedded:
                    vite = subprocess.Popen([node, "node_modules/vite/bin/vite.js", "--mode", "development",
                                             "--host", "127.0.0.1", "--port", str(web_port), "--strictPort"],
                                            cwd=frontend, env=test_env, stdout=subprocess.DEVNULL,
                                            stderr=subprocess.DEVNULL, **hidden)
                deadline = time.monotonic() + 90
                while True:
                    if vite is not None and vite.poll() is not None:
                        raise RuntimeError("Managed frontend exited before readiness.")
                    try:
                        urllib.request.urlopen(f"http://127.0.0.1:{web_port}/login", timeout=2).close()
                        break
                    except (OSError, urllib.error.URLError):
                        if time.monotonic() > deadline:
                            raise RuntimeError("Managed frontend readiness timed out.") from None
                        time.sleep(1)
                browser = subprocess.Popen([node, "node_modules/@playwright/test/cli.js", "test",
                                            "--config=playwright.live.config.ts"], cwd=frontend, env=test_env,
                                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, **hidden)
                output, _ = browser.communicate(timeout=300)
                report = output.decode("utf-8", errors="replace").replace(password, "[REDACTED]")
                report = re.sub(r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", "[REDACTED]", report)
                print(report)
                if browser.returncode:
                    raise RuntimeError("Real browser tests failed.")
                count_query = "SELECT count(*) FROM app.mr_patient WHERE bah='E2E-SYNTHETIC-0001'"
                count = (native.psql("-Atc", count_query) if native else
                         docker("exec", container, "psql", "-U", "postgres", "-d", "mrr_e2e", "-Atc", count_query))
                if count != "1":
                    raise RuntimeError("Database assertion failed: expected exactly one imported synthetic row.")
                print("Live E2E passed; PostgreSQL 16 confirms exactly one synthetic row.")
        finally:
            # Only invocation-owned temporary resources are eligible for cleanup.
            cleanup_resources([lambda: stop_process(browser), lambda: stop_process(vite),
                               lambda: stop_process(backend), image_source.shutdown,
                               image_source.server_close, native.close if native else lambda: docker("rm", "--force", container)])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--embedded", action="store_true", help="Exercise the production frontend served by the candidate JAR, without Vite.")
    parser.add_argument("--native-pg-bin", type=Path, help="POSIX only: initialize a new temporary PostgreSQL 16 cluster using this binary directory.")
    args = parser.parse_args()
    run(args.jar, args.embedded, args.native_pg_bin)
