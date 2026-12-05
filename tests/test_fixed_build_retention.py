import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from hashlib import sha256


HELPER = Path(__file__).resolve().parents[1] / "scripts/retain-fixed-builds.sh"


class FixedBuildRetentionTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.exports = self.base / "fixed-docker"
        self.runs = self.base / "runs"
        self.exports.mkdir()
        self.runs.mkdir()
        (self.base / "aicamera-build.lock").touch()

    def call(self, root, action, keep, run="", pin="ordinary", **options):
        scope = "exports" if root == self.exports else "workspaces"
        return subprocess.run(["bash", str(HELPER), scope, action, str(keep), run, pin],
                              cwd=root, env={**os.environ, **options}, capture_output=True,
                              text=True, check=True).stdout

    @staticmethod
    def name(index):
        return f"20261201-12000{index}-10"

    def apk(self, index, data):
        directory = self.exports / self.name(index)
        directory.mkdir()
        apk = directory / "app-debug.apk"
        apk.write_bytes(data)
        (directory / "app-debug.apk.sha256").write_text(f"{sha256(data).hexdigest()}  app-debug.apk\n")
        (directory / "checks.log").write_text("passed")
        return apk

    def workspace(self, index, marker=True):
        name = self.name(index)
        run = self.runs / name
        compiler = run / "project/app/build/intermediates"
        compiler.mkdir(parents=True)
        (compiler / "classes.bin").write_bytes(b"derived")
        (run / "export").mkdir()
        (run / "export/build.log").write_text(f"AICAMERA_DOCKER_BUILD run={name} scope=v0.1\n" if marker else "other build\n")
        (run / "export/app-debug.apk").write_bytes(b"apk")
        (run / "project/app/build/reports").mkdir()
        (run / "project/app/build/reports/unique.txt").touch()
        (run / "project/source.kt").touch()
        return run

    def test_exports_pin_deduplicate_preserve_evidence_and_skip_unowned(self):
        legacy = self.apk(0, b"legacy")
        pinned = self.apk(1, b"same")
        self.call(self.exports, "finish", 1, pinned.parent.name, "archive")
        older = self.apk(2, b"same")
        self.call(self.exports, "finish", 1, older.parent.name)
        self.assertTrue(os.path.samefile(pinned, older))
        current = self.apk(3, b"new")
        self.call(self.exports, "finish", 1, current.parent.name)
        self.assertFalse(older.exists())
        self.assertTrue((older.parent / "checks.log").exists())
        self.assertTrue((older.parent / "app-debug.apk.sha256").exists())
        self.assertTrue(legacy.exists() and pinned.exists() and current.exists())
        unowned = self.apk(4, b"in progress")
        replaced = self.apk(5, b"built")
        self.call(self.exports, "finish", 1, replaced.parent.name)
        replaced.write_bytes(b"user replacement")
        newest = self.apk(6, b"newest")
        self.call(self.exports, "finish", 1, newest.parent.name)
        self.assertEqual(replaced.read_bytes(), b"user replacement")
        self.assertTrue(unowned.exists())

    def test_new_builds_rotate_whole_runs_and_keep_latest_failure_separately(self):
        old = self.apk(0, b"old")
        self.call(self.exports, "finish", 1, old.parent.name, "rotating")
        first_failure = self.exports / self.name(1)
        first_failure.mkdir()
        self.call(self.exports, "finish", 1, first_failure.name, "failed")
        second_failure = self.exports / self.name(2)
        second_failure.mkdir()
        self.call(self.exports, "finish", 1, second_failure.name, "failed")
        self.assertFalse(first_failure.exists())
        self.assertEqual((self.exports / "latest").resolve(), old.parent)
        self.assertTrue(old.is_file())
        new = self.apk(3, b"new")
        self.call(self.exports, "finish", 1, new.parent.name, "rotating")
        self.assertEqual((self.exports / "latest").resolve(), new.parent)
        self.assertFalse(old.parent.exists())
        self.assertTrue(new.is_file() and second_failure.is_dir())

    def test_transferred_workspace_releases_source_and_build_after_protection_ends(self):
        run = self.workspace(0)
        (run / "input").mkdir()
        self.call(self.runs, "finish", 0, run.name, "exported", AICAMERA_PROTECT_RUNS=run.name)
        self.assertTrue((run / "input").exists())
        self.assertIn(run.name, self.call(self.runs, "report", 0))
        self.assertTrue(run.is_dir())
        self.call(self.runs, "prune", 0)
        self.assertFalse(run.exists())

    def test_workspace_history_is_scoped_and_dry_run_is_read_only(self):
        eligible = self.workspace(0)
        invalid = self.workspace(1, marker=False)
        active = self.workspace(2)
        (active / ".fixed-build-in-progress").touch()
        linked = self.workspace(3)
        outside = self.base / "independent"
        outside.mkdir()
        (outside / "secret-file").touch()
        (linked / "project/app/build/generated").symlink_to(outside, target_is_directory=True)
        reserved = self.workspace(4)
        newer = self.workspace(5)
        args = dict(AICAMERA_HISTORY_THROUGH=reserved.name, AICAMERA_PROTECT_RUNS=reserved.name)
        report = self.call(self.runs, "history-report", 0, **args)
        self.assertIn(f"{eligible.name}/project/app/build/intermediates", report)
        self.assertNotIn("generated", report)
        self.assertTrue((eligible / "export/app-debug.apk").exists())
        self.call(self.runs, "history-prune", 0, **args)
        for r in (eligible, linked):
            self.assertFalse((r / "export/app-debug.apk").exists())
            self.assertFalse((r / "project/app/build/intermediates").exists())
            self.assertTrue((r / "export/build.log").exists())
            self.assertTrue((r / "project/source.kt").exists())
            self.assertTrue((r / "project/app/build/reports/unique.txt").exists())
        self.assertTrue((outside / "secret-file").exists())
        for r in (invalid, active, reserved, newer):
            self.assertTrue((r / "export/app-debug.apk").exists())

    def test_workspace_lock_and_running_process_protect_compilation(self):
        import fcntl
        first = self.workspace(0)
        with (self.base / "aicamera-build.lock").open() as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            command = ["bash", str(HELPER), "workspaces", "finish", "0", first.name, "ordinary"]
            with subprocess.Popen(command, cwd=self.runs, stdout=subprocess.DEVNULL) as child:
                with self.assertRaises(subprocess.TimeoutExpired):
                    child.wait(timeout=.15)
                self.assertTrue((first / "export/app-debug.apk").exists())
                fcntl.flock(lock, fcntl.LOCK_UN)
                self.assertEqual(child.wait(timeout=5), 0)
        self.assertFalse((first / "export/app-debug.apk").exists())
        busy = self.workspace(1)
        with subprocess.Popen(["sleep", "30"], cwd=busy / "project") as user:
            try:
                self.call(self.runs, "finish", 0, busy.name)
                self.assertTrue((busy / "export/app-debug.apk").exists())
            finally:
                user.terminate()


if __name__ == "__main__":
    unittest.main()
