"""Exercise the actual Waitress startup/recovery path against a disposable SQLite file."""
import json
import os
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager, closing
from http.client import HTTPException
from pathlib import Path
import socket
import sqlite3
import subprocess
import sys
import sysconfig
import tempfile
import time
import unittest
from urllib import error, request as http
import uuid

from server.tests.test_delivery import frame_request, proposal, request


ROOT = Path(__file__).resolve().parent.parent
# Windows venv python.exe is a launcher. Own the interpreter that holds the
# sockets and database lock, so wait() means all server handles have closed.
INTERPRETER = sys._base_executable if os.name == "nt" else sys.executable
# Include cold interpreter/Django startup on Windows build hosts.
STARTUP_TIMEOUT = 60


def fixture_server():
    """Run the production entry point, substituting only the upstream model."""
    import django
    from django.core.management import call_command
    from .__main__ import main

    directory = Path(os.environ["AICAMERA_DATA_DIR"])
    django.setup()
    from server import qwen
    from .gallery_ops import change_theme, create_theme, moderate_work, submit_work
    from .models import Account
    from .test_gallery import photo

    if not (directory / "team.sqlite3").exists():
        call_command("migrate", verbosity=0)
        staff = Account.objects.create_superuser("reviewer", password=None)
        user = Account.objects.create_user("student", password="synthetic-test-password")
        theme = create_theme(staff, "校园", "重启样例")
        change_theme(staff, theme.pk, "publish")
        work, _ = submit_work(user, theme.pk, "校园黄昏", uuid.uuid4(), photo())
        moderate_work(staff, work.pk, "approve", work.version)

    class LocalModel:
        def complete(self, prompt, images):
            if (directory / "interrupt-next").exists():
                (directory / "model-entered").touch()
                time.sleep(45)  # Parent terminates this process during the call.
            return proposal()

    qwen.QwenClient = LocalModel
    (directory / "worker.pid").write_text(str(os.getpid()), encoding="ascii")
    main()


def fetch(base, path, data=None, token=None):
    headers = {"Content-Type": "application/json"} if data is not None else {}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = json.dumps(data).encode() if data is not None else None
    try:
        response = http.urlopen(http.Request(base + path, data=body, headers=headers), timeout=15)
    except error.HTTPError as exc:
        response = exc
    with response:
        return response.status, response.read()


def wait_for(check, timeout=STARTUP_TIMEOUT):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if check():
            return
        time.sleep(0.05)
    raise AssertionError("Timed out waiting for the Waitress fixture")


def server_env(directory):
    env = os.environ | {"AICAMERA_DATA_DIR": str(directory), "DJANGO_SETTINGS_MODULE": "admin_backend.settings",
                        "DASHSCOPE_API_KEY": "", "AICAMERA_HTTPS": "0", "AICAMERA_ALLOWED_HOSTS": "127.0.0.1"}
    if os.name == "nt":
        env["PYTHONPATH"] = os.pathsep.join(filter(None, (sysconfig.get_path("purelib"), env.get("PYTHONPATH"))))
    return env


def unused_port():
    with socket.socket() as reservation:
        reservation.bind(("127.0.0.1", 0))
        return reservation.getsockname()[1]


def run_rejected_startup(directory, port):
    return subprocess.run([INTERPRETER, "-m", "admin_backend", "--port", str(port)],
                          env=server_env(directory), cwd=ROOT, capture_output=True, timeout=STARTUP_TIMEOUT)


def interrupted_state(directory):
    with closing(sqlite3.connect(directory / "team.sqlite3")) as db:
        return db.execute("SELECT outcome, model_calls FROM admin_backend_cloudrequest "
                          "WHERE request_id='interrupted'").fetchone()


@contextmanager
def server(directory, port):
    base = f"http://127.0.0.1:{port}"
    with (directory / "server.log").open("ab") as log:
        (directory / "worker.pid").unlink(missing_ok=True)
        process = subprocess.Popen([INTERPRETER, "-c", "from admin_backend.test_restart import fixture_server; fixture_server()",
                                    "--port", str(port)], env=server_env(directory), cwd=ROOT, stdout=log, stderr=log)

        def is_ready():
            if process.poll() is not None:
                raise AssertionError((directory / "server.log").read_text(errors="replace"))
            try:
                return fetch(base, "/health")[0] == 200
            except OSError:
                return False

        try:
            wait_for(is_ready)
            if int((directory / "worker.pid").read_text(encoding="ascii")) != process.pid:
                raise AssertionError("The server must run directly in the process owned by this fixture")
            yield process, base
        finally:
            if process.poll() is None:
                process.kill()
            process.wait(timeout=10)


class WaitressRestartTests(unittest.TestCase):
    def test_team_server_requires_migrations_before_listening(self):
        with tempfile.TemporaryDirectory(prefix="camera-waitress-setup-") as path:
            directory = Path(path)
            result = run_rejected_startup(directory, unused_port())
            self.assertEqual(result.returncode, 1)
            self.assertIn(b"python manage.py migrate", result.stderr)
            with closing(sqlite3.connect(directory / "team.sqlite3")) as db:
                self.assertEqual(db.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall(), [])

    def test_restart_keeps_gallery_session_and_audit_recovers_pending_and_expires_plan(self):
        with tempfile.TemporaryDirectory(prefix="camera-waitress-restart-") as path:
            directory = Path(path)
            port = unused_port()
            with server(directory, port) as (process, base):
                first_pid = process.pid
                status, login = fetch(base, "/v1/auth/login", {"username": "student", "password": "synthetic-test-password"})
                self.assertEqual(status, 200)
                token = json.loads(login)["access_token"]
                themes = fetch(base, "/v1/gallery/themes", token=token)
                works = fetch(base, "/v1/gallery/works", token=token)
                card = json.loads(works[1])["items"][0]
                self.assertEqual(card["title"], "校园黄昏")
                self.assertEqual(json.loads(themes[1])["items"][0]["cover_thumbnail_url"], card["thumbnail_url"])
                detail = f"/v1/gallery/works/{card['id']}"
                display_url = json.loads(fetch(base, detail, token=token)[1])["display_url"]
                image = fetch(base, display_url, token=token)
                self.assertEqual((image[0], image[1][:2]), (200, b"\xff\xd8"))
                status, body = fetch(base, "/v1/composition", request(), token)
                self.assertEqual(status, 200)
                plan = json.loads(body)
                self.assertEqual(plan["metrics"]["calls"], 1)

                (directory / "interrupt-next").touch()
                with ThreadPoolExecutor(1) as pool:
                    unfinished = pool.submit(fetch, base, "/v1/composition", request(request_id="interrupted", revision=2), token)
                    try:
                        wait_for((directory / "model-entered").exists, timeout=10)
                        self.assertEqual(interrupted_state(directory), ("pending", None))
                        contender = run_rejected_startup(directory, unused_port())
                        self.assertEqual(contender.returncode, 1)
                        self.assertIn(b"already using this data directory", contender.stderr)
                        self.assertEqual(interrupted_state(directory), ("pending", None))
                        self.assertEqual(fetch(base, "/health")[0], 200)
                    finally:
                        process.kill()
                        process.wait(timeout=10)
                    with self.assertRaises((OSError, HTTPException)):
                        unfinished.result(timeout=10)

            # The lock is now available, but a failed port bind must also leave pending intact.
            with socket.socket() as occupied:
                occupied.bind(("127.0.0.1", 0))
                occupied.listen()
                unavailable = run_rejected_startup(directory, occupied.getsockname()[1])
                self.assertNotEqual(unavailable.returncode, 0)
                self.assertNotIn(b"already using this data directory", unavailable.stderr)
                self.assertEqual(interrupted_state(directory), ("pending", None))
            with server(directory, port) as (replacement, base):
                self.assertNotEqual(replacement.pid, first_pid)
                status, body = fetch(base, "/v1/auth/me", token=token)
                self.assertEqual((status, json.loads(body)["user"]["username"]), (200, "student"))
                self.assertEqual(fetch(base, "/v1/gallery/themes", token=token), themes)
                self.assertEqual(fetch(base, "/v1/gallery/works", token=token), works)
                self.assertEqual(fetch(base, display_url, token=token), image)
                status, response = fetch(base, "/v1/filters", frame_request(plan), token)
                self.assertEqual((status, json.loads(response)["reason_code"]), (409, "PLAN_STALE"))
                with closing(sqlite3.connect(directory / "team.sqlite3")) as db:
                    rows = db.execute("SELECT outcome, http_status, reason_code, model_calls FROM admin_backend_cloudrequest ORDER BY id").fetchall()
                    self.assertEqual((rows[0][0], rows[0][1], rows[0][3]), ("success", 200, 1))
                    self.assertEqual(rows[1:], [("unknown", None, "PROCESS_RESTART", None), ("failed", 409, "PLAN_STALE", 0)])
                    audit = db.execute("SELECT action FROM admin_backend_adminaction ORDER BY id").fetchall()
                    self.assertEqual([row[0] for row in audit], ["create_theme", "publish_theme", "submit", "approve"])
