import pathlib
import shutil
import subprocess
import tempfile
import unittest


ROOT = pathlib.Path(__file__).resolve().parents[1]


class CapturePerfettoTest(unittest.TestCase):
    def test_stubbed_capture_saves_config_query_and_binary_without_device(self):
        with tempfile.TemporaryDirectory() as temp:
            root = pathlib.Path(temp)
            scripts = root / "scripts"
            scripts.mkdir()
            for name in ("capture-perfetto.sh", "perfetto-camera.pbtx"):
                shutil.copy(ROOT / "scripts" / name, scripts / name)
            adb = scripts / "adb.sh"
            adb.write_text("""#!/usr/bin/env bash
case "$*" in
  'shell perfetto --query') printf 'mock data sources\\n' ;;
  'shell perfetto -c - --txt -o '*) cat > /dev/null ;;
  'exec-out cat '*) printf '\\001\\002\\003' ;;
  *) exit 2 ;;
esac
""")
            adb.chmod(0o755)
            output = root / "capture"
            subprocess.run(["bash", str(scripts / "capture-perfetto.sh"), str(output), "60"], check=True, capture_output=True)
            self.assertIn("duration_ms: 60000", (output / "config.pbtx").read_text())
            self.assertIn("mock data sources", (output / "perfetto-query.txt").read_text())
            self.assertEqual((output / "session_trace.perfetto-trace").read_bytes(), b"\x01\x02\x03")
            self.assertIn("not proof of display presentation", (output / "capture.txt").read_text())

    def test_rejects_duration_outside_range_before_touching_device(self):
        with tempfile.TemporaryDirectory() as temp:
            output = pathlib.Path(temp) / "capture"
            result = subprocess.run(["bash", str(ROOT / "scripts" / "capture-perfetto.sh"), str(output), "61"], capture_output=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
