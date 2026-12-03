import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from tools.tracking_eval.evaluate import plan_replay_inputs
from tools.tracking_eval.run import pack_inputs, replay, score_virtual_centers


class TrackingTransferTest(unittest.TestCase):
    def test_only_returned_cloud_plans_are_published_and_scored(self):
        # Model output and transport are controlled; exercise the actual publication and scoring paths.
        clouds = {
            "refine": {"planningRequests": 1, "planId": "p1", "failure": None,
                       "referenceIndex": 0, "referenceCrop": [.1, .1, .7, .7]},
            "need_reframe": {"planningRequests": 1, "planId": "p2", "failure": None, "referenceCrop": None},
            "http_error": {"planningRequests": 1, "planId": None, "failure": "HTTP 503", "referenceCrop": None},
            "no_reference": {"planningRequests": 0, "planId": None, "failure": None, "referenceCrop": None},
        }
        sequences = [{"id": seq, "scenario": seq} for seq in clouds]

        def transport(*args, **kwargs):
            if args[0] == "pull":
                seq = Path(args[1]).parent.name
                payload = {"sequenceId": seq, "mode": "step", "cloud": clouds[seq],
                           "frames": [{"frameIndex": 0, "cloud": {"virtualCenter": [.4, .4]}}]}
                Path(args[2]).write_text(json.dumps(payload))
            if args[:2] == ("shell", "echo replay-device-online"):
                return "replay-device-online"
            return ""

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "manifest.json").write_text(json.dumps({"sequences": sequences}))
            (root / "instrumentation").mkdir()
            with (patch("tools.tracking_eval.run.adb", side_effect=transport),
                  patch("tools.tracking_eval.run.checked"),
                  patch("tools.tracking_eval.run.pack_inputs", return_value=1),
                  patch("tools.tracking_eval.run.cloud_windows", return_value=[[0, 0, 1, 1]])):
                failures = replay(root, root, ["step"], "test-device", "token", "http://test", 1)
            errors = {item["sequenceId"]: item["error"] for item in failures}
            self.assertEqual(set(errors), {"http_error", "no_reference"})
            self.assertIn("HTTP 503", errors["http_error"])
            for seq in errors:
                stem = root / "instrumentation" / f"{seq}-step"
                self.assertEqual(json.loads(stem.with_suffix(".partial.json").read_text())["cloud"], clouds[seq])
                self.assertEqual(json.loads(stem.with_suffix(".error.json").read_text())["error"], errors[seq])
                self.assertFalse((root / "predictions" / "step" / f"{seq}.json").exists())
            completed, execution = plan_replay_inputs(root, sequences, ["step"], allow_incomplete=True)["step"]
            self.assertEqual([row["id"] for row, _ in completed], ["refine", "need_reframe"])
            self.assertEqual((execution["completed"], execution["requested"]), (2, 4))
            self.assertEqual(set(execution["failed"]), set(errors))
            scores = [json.loads(path.read_text())["cloud"]["geometryScore"] for _, path in completed]
            self.assertEqual([score["projectedFrames"] for score in scores], [1, 0])

    def test_cloud_replay_uses_rendered_zoom_without_future_target_positions(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            frame = root / "source.jpg"
            frame.write_bytes(b"fixture")
            (root / "manifest.json").write_text(json.dumps({
                "sequenceId": "s1", "fps": 25, "tap": {"frameIndex": 0, "x": .4, "y": .4},
                "frames": [{"timestampMs": 0, "path": frame.name, "targetBox": [0, 0, 1, 1]}],
            }))
            pack_inputs(root, root / "transfer.tar", [1.6])
            with tarfile.open(root / "transfer.tar") as tar:
                manifest = json.load(tar.extractfile("manifest.json"))
            self.assertEqual(manifest["frames"], [{"timestampMs": 0, "path": "frame-00000.jpg", "zoomRatio": 1.6}])
            with self.assertRaises(ValueError):
                pack_inputs(root, root / "transfer.tar", [8])

    def test_cloud_projection_score_uses_camera_path_and_skips_paused_frames(self):
        result = {"cloud": {"referenceIndex": 0, "referenceCrop": [.1, .15, .7, .75]},
                  "frames": [{"cloud": {"virtualCenter": [0.4, 0.45]}},
                             {"cloud": {"virtualCenter": [0.6, 0.7]}}, {"cloud": {"virtualCenter": None}}]}
        score = score_virtual_centers(result, [[0,0,1,1], [.1,.1,.5,.5], [.2,.2,.5,.5]])
        self.assertEqual(score["projectedFrames"], 2)
        self.assertLess(score["rmsCenterError"], 1e-12)
        self.assertNotIn("centerErrorHost", result["frames"][2]["cloud"])

    def test_only_pixels_timing_and_one_click_reach_device(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "input"
            source.mkdir()
            (root / "truth.json").write_text("private annotations")
            source.joinpath("subject-left-0.42.jpg").write_bytes(b"pixels")
            manifest = {"sequenceId": "s1", "fps": 25, "futureBoxes": [1, 2],
                        "tap": {"frameIndex": 0, "x": .3, "y": .4, "box": [.1, .3, .5, .2]},
                        "frames": [{"path": "subject-left-0.42.jpg", "timestampMs": 0, "truth": "target"}]}
            source.joinpath("manifest.json").write_text(json.dumps(manifest))
            archive = root / "input.tar"
            self.assertEqual(pack_inputs(source, archive), 1)
            with tarfile.open(archive) as tar:
                self.assertEqual(tar.getnames(), ["frame-00000.jpg", "manifest.json"])
                request = json.load(tar.extractfile("manifest.json"))
                self.assertEqual(request, {"sequenceId": "s1", "fps": 25,
                                 "tap": {"frameIndex": 0, "x": .3, "y": .4},
                                 "frames": [{"path": "frame-00000.jpg", "timestampMs": 0}]})
            manifest["frames"][0]["path"] = "../other.jpg"
            source.joinpath("manifest.json").write_text(json.dumps(manifest))
            with self.assertRaises(ValueError):
                pack_inputs(source, archive)
