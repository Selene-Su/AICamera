import copy
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

try:
    from tools.tracking_eval import fixtures
except ModuleNotFoundError as error:
    if error.name not in {"cv2", "numpy"}:
        raise
    fixtures = None


@unittest.skipIf(fixtures is None, "requires tracking_eval/requirements.txt")
class TrackingFixturesTest(unittest.TestCase):
    def setUp(self):
        self.dataset = fixtures.DATASET.with_name("curve.json")
        self.config = json.loads(self.dataset.read_text())
        self.scene = self.config["scenes"][0]

    def test_curve_moves_off_chord_and_holds_at_both_ends(self):
        def window(index):
            return fixtures.viewport(self.scene, index, (2304, 3072), (480, 640))

        def center(box):
            x, y, w, h = box
            return (x + w / 2, y + h / 2)

        first, middle, last = window(12), window(28), window(43)
        self.assertEqual(window(0), first)
        for a, b in zip(window(63), last):
            self.assertAlmostEqual(a, b)
        x0, y0 = center(first)
        x1, y1 = center(last)
        xm, ym = center(middle)
        chord_y = y0 + (y1 - y0) * (xm - x0) / (x1 - x0)
        self.assertGreater(ym - chord_y, .08)
        self.assertGreater(first[3], middle[3])
        self.assertGreater(middle[3], last[3])
        for position, target in zip(center(last), self.scene["tap"]):
            self.assertAlmostEqual(position, target)

    def test_projected_ground_truth_matches_pixels_on_curve(self):
        self.config["frameSize"] = [160, 160]
        self.scene.update(frameCount=5, camera=[[0, .4, .5, .6], [4, .6, .5, .5]],
                          cameraBezier={"0": [[.42, .60], [.58, .64]]},
                          target=[.45, .45, .1, .1], tap=[.5, .5])
        image = fixtures.np.zeros((400, 400, 3), dtype="uint8")
        image[180:220, 180:220] = 255
        with tempfile.TemporaryDirectory() as tmp:
            destination = Path(tmp)
            fixtures.render_sequence(destination, self.config, self.scene, image, 1)
            sequence = destination / self.scene["id"]
            inputs = json.loads((sequence / "input/manifest.json").read_text())
            truth = json.loads((sequence / "truth.json").read_text())
            for frame, expected in zip(inputs["frames"], truth["frames"]):
                pixels = fixtures.cv2.imread(str(sequence / "input" / frame["path"]))
                ys, xs = fixtures.np.where(pixels[:, :, 0] > 128)
                observed = (min(xs), min(ys), max(xs) + 1, max(ys) + 1)
                x, y, w, h = expected["bbox"]
                for edge, normalized in zip(observed, (x, y, x + w, y + h)):
                    self.assertAlmostEqual(edge, normalized * 160, delta=1)
                self.assertEqual(expected["timestampMs"], frame["timestampMs"])
                self.assertTrue(expected["visible"])
                self.assertEqual(set(frame), {"path", "timestampMs"})
            self.assertAlmostEqual(inputs["tap"]["x"], 2/3)

    def test_invalid_curve_and_unsafe_scene_id_are_rejected(self):
        for change in ({"id": "../outside"}, {"id": "_bad"}, {"tapFrame": 1},
                       {"cameraBezier": {"43": [[0, 0], [1, 1]]}},
                       {"cameraBezier": {"12": [[0, 0]]}},
                       {"cameraBezier": {"12": [[0, 0], [1, float("nan")]]}}):
            with self.subTest(change=change):
                cfg = copy.deepcopy(self.config)
                cfg["scenes"][0].update(change)
                with self.assertRaises(ValueError):
                    fixtures.validate_dataset(cfg)

    def test_overview_uses_the_frame_windows_and_stays_on_host(self):
        from PIL import Image

        image = fixtures.checksummed_photo(self.dataset.parent, self.scene["photo"])
        with tempfile.TemporaryDirectory() as tmp:
            destination = Path(tmp)
            fixtures.render_sequence(destination, self.config, self.scene, image, 1, overview=True)
            seq = destination / self.scene["id"]
            with Image.open(seq / "overview.jpg") as sheet:
                self.assertEqual(sheet.format, "JPEG")
                sheet.load()
            trace = json.loads((seq / "viewports.json").read_text())
            inputs = json.loads((seq / "input/manifest.json").read_text())
            self.assertEqual(trace["sequenceId"], self.scene["id"])
            self.assertEqual(len(trace["frames"]), self.scene["frameCount"])
            for i, (row, frame) in enumerate(zip(trace["frames"], inputs["frames"], strict=True)):
                self.assertEqual(row["frameIndex"], i)
                self.assertEqual(row["timestampMs"], frame["timestampMs"])
                expected = fixtures.viewport(self.scene, i, (image.shape[1], image.shape[0]), self.config["frameSize"])
                self.assertEqual(row["viewport"], list(expected))
                self.assertEqual(set(frame), {"path", "timestampMs"})
            self.assertEqual(set(inputs), {"sequenceId", "fps", "frames", "tap"})
            self.assertEqual({p.name for p in (seq / "input").iterdir()}, {"manifest.json", "frames"})
            frame_files = {p.name for p in (seq / "input/frames").iterdir()}
            self.assertEqual(frame_files, {Path(f["path"]).name for f in inputs["frames"]})

    def test_custom_cli_refuses_to_overwrite_existing_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp)
            existing = output / "manifest.json"
            existing.write_text("previous run")
            result = subprocess.run([sys.executable, fixtures.__file__, "--dataset", self.dataset, "--output", output],
                                    capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("new or empty", result.stderr)
            self.assertEqual(list(output.iterdir()), [existing])
            self.assertEqual(existing.read_text(), "previous run")
