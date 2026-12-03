import copy
import hashlib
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

    def test_custom_photo_windows_share_endpoints_and_keep_class_on_host(self):
        from tools.tracking_eval.photo_motion import photo_dataset
        image_path = self.dataset.parents[2] / "cloud_eval/samples/moraine-lake.jpg"
        config = photo_dataset(image_path, [64, 96, 864, 576], [250, 200, 960, 640],
                               [500, 320, 560, 380], "bird", tap=[543, 346])
        line, curve = config["scenes"]
        self.assertEqual(config["frameSize"], [800, 480])
        def view(scene, i):
            return fixtures.viewport(scene, i, (1280, 960), config["frameSize"])
        for i in (0, 14, 46, 63):
            for a, b in zip(view(line, i), view(curve, i)):
                self.assertAlmostEqual(a, b)
        self.assertNotEqual(view(line, 30), view(curve, 30))
        # The requested final box uses a different aspect. The fixed-aspect
        # renderer contains it in the final viewport while preserving its center.
        x, y, w, h = view(curve, 63)
        self.assertLessEqual(x, 250 / 1280)
        self.assertGreaterEqual(x + w, 960 / 1280)
        self.assertAlmostEqual((x + w / 2) * 1280, 605)
        self.assertAlmostEqual((y + h / 2) * 960, 420)
        config["frameSize"] = [100, 60]
        curve["frameCount"] = 1
        image = fixtures.np.zeros((960, 1280, 3), dtype="uint8")
        with tempfile.TemporaryDirectory() as tmp:
            fixtures.render_sequence(Path(tmp), config, curve, image, 1)
            seq = Path(tmp) / curve["id"]
            self.assertEqual(json.loads((seq / "truth.json").read_text())["expectedLabel"], "bird")
            inputs = json.loads((seq / "input/manifest.json").read_text())
            self.assertEqual(set(inputs), {"sequenceId", "fps", "tap", "frames"})
            self.assertAlmostEqual(inputs["tap"]["x"], (543 - 64) / 800)
            self.assertAlmostEqual(inputs["tap"]["y"], (346 - 96) / 480)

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

    def test_followed_plan_projects_crop_and_preserves_the_initial_feed(self):
        from PIL import Image
        from tools.tracking_eval.evaluate import load_fixtures
        from tools.tracking_eval.follow_plan import follow_run, verify_opening
        from tools.tracking_eval.photo_motion import photo_dataset

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            photo = root / "source.png"
            Image.effect_noise((120, 90), 20).convert("RGB").save(photo)
            config = photo_dataset(photo, (12, 9, 96, 72), (24, 18, 84, 63), (54, 39, 66, 51), "region")
            config["frameSize"] = [80, 60]
            config["scenes"] = [config["scenes"][1]]
            scene = config["scenes"][0]
            seq = scene["id"]
            original, generated, run = root / "original", root / "generated", root / "run"
            fixtures.generate(original, photo, config, "standard", True)
            item = next(load_fixtures(original, Image))
            prediction = run / f"predictions/step/{seq}.json"
            prediction.parent.mkdir(parents=True)
            # A synthetic device response exercises only the geometry contract of this unit test.
            fixtures.write_json(prediction, {"deviceComposition": {"referenceIndex": 4, "planId": "test",
                "referenceZoom": 1.6, "referenceCrop": [.3, .3, .8, .8]}, "frames": [{"deviceComposition": {"targetZoom": 3.2}}]})
            score = {"fixtureSha256": item["sha256"], "predictionSha256": hashlib.sha256(prediction.read_bytes()).hexdigest()}
            (run / "evaluation").mkdir()
            fixtures.write_json(run / "evaluation/summary.json", {"modes": {"step": {"sequences": {seq: score}}}})
            new_config, plan, old_dir = follow_run(config, run, seq, original)
            new_scene = new_config["scenes"][0]
            aligned = fixtures.viewport(new_scene, plan["panEndsAt"], (120, 90), (80, 60))
            final = fixtures.viewport(new_scene, new_scene["frameCount"] - 1, (120, 90), (80, 60))
            self.assertEqual(plan["openingThroughFrame"], 14)
            self.assertAlmostEqual(aligned[2], .7)
            for actual, expected in zip(final, [.31, .31, .35, .35], strict=True):
                self.assertAlmostEqual(actual, expected)
            faster, fast_plan, _ = follow_run(config, run, seq, original, zoom_frames=8, tail_frames=64)
            self.assertEqual(faster["scenes"][0]["frameCount"], new_scene["frameCount"])
            self.assertEqual(fast_plan["zoomEndsAt"] - fast_plan["zoomBeginsAt"], 8)
            self.assertEqual(fast_plan["finalSourceViewportXYWH"], plan["finalSourceViewportXYWH"])
            fixtures.generate(generated, photo, new_config, plan["profile"], True)
            verify_opening(old_dir, generated / seq, 14)
            (generated / seq / "input/frames/0004.jpg").write_bytes(b"changed reference frame")
            with self.assertRaisesRegex(ValueError, "opening differs"):
                verify_opening(old_dir, generated / seq, 14)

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
