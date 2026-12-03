"""Exercise collection validation with a fake ADB and no connected device."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SOURCE_ROOT = Path(__file__).resolve().parents[1]
HEADER = "frame_id,stage,app_monotonic_ns,detail\n"
FAKE_ADB = r'''#!/usr/bin/env python3
import os
from pathlib import Path
import sys

args = sys.argv[1:]
if args[:1] == ['-s']:
    args = args[2:]
fixtures = Path(os.environ['FAKE_ADB_FIXTURES'])
if args == ['get-state']:
    sys.stdout.write('device\n')
elif args[:2] == ['shell', 'cat']:
    path = fixtures / Path(args[2]).name
    sys.stdout.buffer.write(path.read_bytes())
else:
    sys.stdout.write('fixture\n')
'''


class CollectPerformanceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / "scripts").mkdir()
        self.fixtures = self.root / "fixtures"
        self.fixtures.mkdir()
        shutil.copy2(SOURCE_ROOT / "scripts/collect-performance.sh", self.root / "scripts")
        fake_adb = self.root / "scripts/adb.sh"
        fake_adb.write_text(FAKE_ADB, encoding="utf-8")
        fake_adb.chmod(0o755)
        model = self.root / "app/src/main/assets/models/yolo26s_w8a32.tflite"
        model.parent.mkdir(parents=True)
        model.write_bytes(b"test model")

    def collect(self, stages, *, ai_enabled=True, sha_override=None, mode="A4"):
        rows = [f'{index},{stage},{index * 100},""\n' for index, stage in enumerate(stages, 1)]
        canonical = (HEADER + "".join(rows)).encode("utf-8")
        expected = sha_override or hashlib.sha256(canonical).hexdigest()
        profile = {"session": {"mode": mode, "aiEnabled": ai_enabled, "demoScenario": 0,
                               "pipelineSha256": expected}}
        (self.fixtures / "device_profile.json").write_text(json.dumps(profile), encoding="utf-8")
        # Simulate Windows ADB converting shell output line endings to CRLF.
        (self.fixtures / "pipeline_baseline.csv").write_bytes(canonical.replace(b"\n", b"\r\n"))
        env = dict(os.environ, FAKE_ADB_FIXTURES=str(self.fixtures))
        result = subprocess.run(
            ["bash", str(self.root / "scripts/collect-performance.sh"), mode, "fixture-serial"],
            cwd=self.root, env=env, capture_output=True, text=True, check=False,
        )
        saved = [line.removeprefix("Saved snapshot to ") for line in result.stdout.splitlines()
                 if line.startswith("Saved snapshot to ")]
        self.assertEqual(len(saved), 1, result.stdout + result.stderr)
        return result, Path(saved[0]), canonical

    def test_valid_profile_hash_and_crlf_csv_are_normalized(self):
        result, output, canonical = self.collect(["inference_end", "overlay_on_draw"])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((output / "pipeline_baseline.csv").read_bytes(), canonical)

    def test_tampered_hash_is_rejected(self):
        result, output, _ = self.collect(["inference_end", "overlay_on_draw"], sha_override="0" * 64)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("do not belong to the same complete export", result.stderr)
        self.assertIn("validation failed", (output / "collection.txt").read_text(encoding="utf-8"))

    def test_missing_inference_or_draw_and_disabled_ai_are_rejected(self):
        cases = [(["overlay_on_draw"], True, "inference_end"),
                 (["inference_end"], True, "overlay_on_draw"),
                 (["inference_end", "overlay_on_draw"], False, "AI enabled")]
        for stages, enabled, message in cases:
            with self.subTest(stages=stages, ai_enabled=enabled):
                result, _, _ = self.collect(stages, ai_enabled=enabled)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(message, result.stderr)

    def test_a5_requires_successful_tracking_fusion_and_draw_without_requiring_detector_per_lk_frame(self):
        result, output, canonical = self.collect(["tracker_result", "tracker_update", "fusion_end", "overlay_on_draw"], mode="A5")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((output / "pipeline_baseline.csv").read_bytes(), canonical)
        incomplete, _, _ = self.collect(["tracker_result", "fusion_end", "overlay_on_draw"], mode="A5")
        self.assertNotEqual(incomplete.returncode, 0)
        self.assertIn("tracker_update", incomplete.stderr)


if __name__ == "__main__":
    unittest.main()
