import json
from pathlib import Path
import subprocess
import tempfile
import unittest

from tools.tracking_eval.camera_video import export_video, find_ffmpeg


class CameraVideoTest(unittest.TestCase):
    def setUp(self):
        try:
            from PIL import Image
            self.ffmpeg = find_ffmpeg(None)
        except (ImportError, ValueError):
            self.skipTest("Install tools/tracking_eval/requirements.txt for camera video integration")
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.directory = self.root / "scene" / "input"
        self.directory.mkdir(parents=True)
        self.manifest = self.directory / "manifest.json"
        self.output = self.root / "sample.mp4"
        index = {"sequences": [{"id": "scene", "source": {
            "title": "Two swatches", "author": "Example", "license": "CC0",
            "sourceUrl": "https://example.org/photo", "licenseUrl": "https://example.org/license"}}]}
        (self.root / "manifest.json").write_text(json.dumps(index))
        self.frames = [{"path": "b.jpg", "timestampMs": 0}, {"path": "a.jpg", "timestampMs": 100}]
        self.write_manifest()
        for name, color in (("b.jpg", "red"), ("a.jpg", "blue"), ("unlisted.jpg", "green")):
            Image.new("RGB", (32, 48), color).save(self.directory / name)

    def write_manifest(self):
        self.manifest.write_text(json.dumps({"sequenceId": "scene", "fps": 10,
                                            "privateLabel": "ground-truth-secret", "frames": self.frames}))

    def test_video_has_only_whitelisted_pixels_in_order_holds_and_source_credit(self):
        ffmpeg = self.ffmpeg
        self.assertEqual(export_video(self.manifest, self.output, .2, .1, ffmpeg), (5, 10))
        raw = subprocess.check_output([ffmpeg, "-v", "error", "-i", str(self.output),
                                       "-f", "rawvideo", "-pix_fmt", "rgb24", "-"])
        frame_bytes = 32 * 48 * 3
        self.assertEqual(len(raw), 5 * frame_bytes)
        for index in range(5):
            r, g, b = raw[index * frame_bytes:index * frame_bytes + 3]
            self.assertGreater(r if index < 3 else b, 235)
            self.assertLess(max(g, b if index < 3 else r), 20)
        metadata = subprocess.check_output([ffmpeg, "-v", "error", "-i", str(self.output),
                                            "-f", "ffmetadata", "-"], text=True)
        for text in ("Example", "CC0", "Two swatches", "https://example.org/photo", "https://example.org/license"):
            self.assertIn(text, metadata)
        self.assertNotIn("ground-truth-secret", metadata)
        original = self.output.read_bytes()
        with self.assertRaises(FileExistsError):
            export_video(self.manifest, self.output)
        self.assertEqual(self.output.read_bytes(), original)

    def test_escaped_jpeg_and_irregular_timing_fail_without_partial_output(self):
        self.frames[1]["path"] = "../../truth.jpg"
        self.write_manifest()
        with self.assertRaisesRegex(ValueError, "Unexpected JPEG path"):
            export_video(self.manifest, self.output)
        self.assertFalse(self.output.exists())
        self.frames[1] = {"path": "a.jpg", "timestampMs": 520}
        self.write_manifest()
        with self.assertRaisesRegex(ValueError, "frame rate"):
            export_video(self.manifest, self.output)
        self.assertFalse(self.output.exists())

    def test_calibrated_window_contains_the_entire_view_and_handles_large_unused_margins(self):
        from PIL import Image

        # Distinct quadrants expose a cropped or transposed view.
        image = Image.new("RGB", (95, 127), "red")
        image.paste("green", (48, 0, 95, 64))
        image.paste("blue", (0, 64, 48, 127))
        image.paste("yellow", (48, 64, 95, 127))
        image.save(self.directory / "b.jpg")
        image.save(self.directory / "a.jpg")
        for label, region, left, top, width, height in (
            ("calibrated", (0, .21875, .5625, .5625), 0, 28, 54, 72),
            ("off-center", (.5, .75, .25, .25), 48, 96, 24, 32),
        ):
            with self.subTest(label=label):
                dest = self.root / (label + ".mp4")
                export_video(self.manifest, dest, ffmpeg=self.ffmpeg, preview_window=region)
                rgb = subprocess.check_output([self.ffmpeg, "-v", "error", "-i", str(dest),
                                              "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"])
                decoded = Image.frombytes("RGB", (96, 128), rgb)
                for x, y, expected in ((.25, .25, (255, 0, 0)), (.75, .25, (0, 128, 0)),
                                       (.25, .75, (0, 0, 255)), (.75, .75, (255, 255, 0))):
                    actual = decoded.getpixel((left + round(x * width), top + round(y * height)))
                    self.assertLess(max(abs(a - b) for a, b in zip(actual, expected)), 25)
        for rect in ((-.1, 0, .5, .5), (0, 0, .5, 1.1), (0, .5, .3, 0), (0, 0, .001, .001)):
            with self.assertRaisesRegex(ValueError, "Preview window"):
                export_video(self.manifest, self.output, ffmpeg=self.ffmpeg, preview_window=rect)
        self.assertFalse(self.output.exists())
