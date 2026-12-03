import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "tools" / "tracking_eval" / "evaluate.py"
SPEC = importlib.util.spec_from_file_location("tracking_evaluate", SCRIPT)
EVAL = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(EVAL)


TARGET = [.1, .2, .2, .2]
DISTRACTOR = [.6, .2, .2, .2]


def frame(index, box=TARGET, visible=True, distractors=(), interval=33):
    return {"frameIndex": index, "timestampMs": index * interval, "bbox": box,
            "visible": visible, "distractorBoxes": list(distractors)}


def prediction(index, box=TARGET, status="TRACKING", identity=1, latency=None, interval=33):
    return {"frameIndex": index, "timestampMs": index * interval, "bbox": box, "status": status,
            "trackId": identity, "latencyMs": latency}


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value), encoding="utf-8")


def write_fixture(fixtures, identifier, Image):
    directory = fixtures / identifier
    frames = [frame(index) for index in range(6)]
    write_json(directory / "truth.json", {"sequenceId": identifier, "frames": frames})
    images = [{"path": f"{index}.jpg", "timestampMs": row["timestampMs"]} for index, row in enumerate(frames)]
    write_json(directory / "input/manifest.json", {"sequenceId": identifier, "fps": 30, "frames": images,
               "tap": {"frameIndex": 0, "x": .15, "y": .3}})
    for row in images:
        Image.new("RGB", (320, 241), color="#71889a").save(directory / "input" / row["path"])
    return frames


def write_failure(run, identifier, mode="step"):
    log = f"instrumentation/{identifier}-{mode}.txt"
    marker = run / f"instrumentation/{identifier}-{mode}.error.json"
    write_json(marker, {"sequenceId": identifier, "mode": mode, "error": "process crashed", "log": log})
    (run / log).write_text("INSTRUMENTATION_RESULT: Process crashed.\n", encoding="utf-8")
    return marker


def score(truth, preds):
    rows = EVAL.score_frames(truth, {row["frameIndex"]: row for row in preds}, 0, (640, 480))
    initial, recoveries = EVAL.lock_events(rows, 0)
    return {"rows": rows, "initial": initial, "recoveries": recoveries}


class TrackingEvaluationTest(unittest.TestCase):
    def test_detector_scores_same_frame_target_separately_from_tracked_label(self):
        observations = [
            [{"bbox": TARGET, "label": "person"}],
            [{"bbox": DISTRACTOR, "label": "person"}, {"bbox": TARGET, "label": "chair"}],
            [],
            None,
        ]
        rows = [{"truth": frame(i), "prediction": {"targetLabel": "person", "detections": detections}}
                for i, detections in enumerate(observations)]
        scores = EVAL.detector_recognition(rows, "person")
        self.assertEqual(scores["observedDetectorFrames"], 3)
        self.assertEqual(scores["matchedExpectedLabel"], 1)
        self.assertEqual(scores["labelsAtTarget"], {"person": 1, "chair": 1})
        self.assertIsNone(EVAL.detector_recognition(rows, None))

    def test_scores_loss_switch_and_recovery_without_hiding_missing_observations(self):
        truth = [frame(index, visible=index not in (3, 4), distractors=[DISTRACTOR]) for index in range(11)]
        preds = [prediction(index, latency=idx) for idx, index in enumerate((0, 1, 2), start=1)]
        preds += [prediction(3, DISTRACTOR), prediction(4, None, "LOST"), prediction(5, DISTRACTOR)]
        preds += [prediction(index, identity=2) for index in (7, 8, 9)]
        preds += [prediction(10, [.3, .2, .2, .2], identity=2)]
        result = score(truth, preds)
        metrics = EVAL.summarize([result])
        self.assertEqual(result["initial"], {"success": True, "timeMs": 66, "confirmationFrame": 2})
        self.assertEqual(result["recoveries"], [
            {"startFrame": 5, "confirmationFrame": 9, "timeMs": 132},
            {"startFrame": 10, "confirmationFrame": None, "timeMs": None},
        ])
        self.assertAlmostEqual(metrics["visibleIou"]["mean"], 6 / 9)
        self.assertAlmostEqual(metrics["visibleLossRate"], 1 / 9)
        self.assertAlmostEqual(metrics["visibleMissRate"], 3 / 9)
        self.assertEqual(metrics["hiddenActiveRate"], .5)
        self.assertEqual(metrics["wrongTargetFrames"], 2)
        self.assertEqual(metrics["wrongTargetEpisodes"], 2)
        self.assertEqual(metrics["identityChanges"], 1)
        self.assertEqual(metrics["missingPredictionFrames"], 1)
        self.assertEqual(metrics["latencyMs"]["samples"], 3)
        self.assertEqual(metrics["latencyMs"]["p95"], 3)
        self.assertEqual(result["rows"][6]["failureReasons"], ["missing_prediction", "visible_lost"])
        self.assertIn("drift", result["rows"][10]["failureReasons"])

    def test_motion_compensation_does_not_count_linear_error_as_jitter(self):
        actual = [frame(index, [.05 * index + .1, .2, .4, .4]) for index in range(4)]
        estimates = [prediction(index, [.06 * index + .1, .2, .4, .4]) for index in range(4)]
        result = score(actual, estimates)
        metrics = EVAL.summarize([result])
        self.assertEqual(metrics["jitterDiagonal"]["samples"], 2)
        self.assertAlmostEqual(metrics["jitterDiagonal"]["max"], 0)
        self.assertAlmostEqual(metrics["driftDiagonal"]["max"], .024)
        self.assertAlmostEqual(metrics["centerErrorDiagonal"]["p95"], .024)
        estimates[1]["bbox"][0] += .03
        self.assertAlmostEqual(EVAL.summarize([score(actual, estimates)])["jitterDiagonal"]["max"], .024)

    def test_late_initial_lock_fails_fixed_window_and_hidden_tail_is_not_recovery_attempt(self):
        actual = [frame(index, visible=index != 6, interval=400) for index in range(7)]
        estimates = [prediction(index, interval=400) for index in (1, 2, 3, 4, 5)]
        result = score(actual, estimates)
        self.assertFalse(result["initial"]["success"])
        self.assertEqual(result["recoveries"], [])

    def test_recovering_with_retained_box_does_not_count_as_lock_or_center_sample(self):
        actual = [frame(index) for index in range(3)]
        estimates = [prediction(index, status="RECOVERING") for index in range(3)]
        result = score(actual, estimates)
        self.assertFalse(result["initial"]["success"])
        metrics = EVAL.summarize([result])
        self.assertEqual(metrics["visibleLossRate"], 1)
        self.assertEqual(metrics["centerErrorDiagonal"]["samples"], 0)
        self.assertIsNone(metrics["latencyMs"]["p95"])

    def test_rejects_duplicate_or_mismatched_prediction_timestamp(self):
        fixture = {"id": "case", "truth": [frame(0)]}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "result.json"
            payload = {"schemaVersion": 1, "sequenceId": "case", "mode": "step"}
            for records in ([prediction(0), prediction(0)], [dict(prediction(0), timestampMs=12)]):
                write_json(path, dict(payload, frames=records))
                with self.assertRaisesRegex(ValueError, "invalid/repeated frame or timestamp"):
                    EVAL.load_predictions(path, fixture, "step")

    def test_baseline_rejects_different_mode_or_device(self):
        report = {"scoringVersion": EVAL.SCORING_VERSION, "rules": EVAL.RULES, "fixtureSha256": "fixture",
                  "run": {"device": "Phone", "fingerprint": "ROM", "deviceIdSha256": "device-hash"},
                  "modes": {"step": {}}}
        self.assertTrue(EVAL.check_baseline(report, report))
        self.assertFalse(EVAL.check_baseline(report, dict(report, run={})))
        with self.assertRaisesRegex(ValueError, "replay modes"):
            EVAL.check_baseline(report, dict(report, modes={"realtime": {}}))
        with self.assertRaisesRegex(ValueError, "fingerprint differ"):
            EVAL.check_baseline(report, dict(report, run=dict(report["run"], fingerprint="other")))
        with self.assertRaisesRegex(ValueError, "different physical devices"):
            EVAL.check_baseline(report, dict(report, run=dict(report["run"], deviceIdSha256="other")))

    def test_latency_direction_requires_device_and_enough_samples(self):
        metric = EVAL.COMPARABLE_METRICS[EVAL.RUNTIME_METRIC]
        old = {"latencyMs": {"samples": 21, "p95": 6}}
        now = {"latencyMs": {"samples": 21, "p95": 3}}
        self.assertEqual(EVAL.compare_metric(now, old, *metric, True)["judgement"], "更好")
        self.assertEqual(EVAL.compare_metric(old, now, *metric, True)["judgement"], "更差")
        self.assertEqual(EVAL.compare_metric(now, now, *metric, True)["judgement"], "持平")
        self.assertIsNone(EVAL.compare_metric(now, old, *metric, False)["delta"])
        now["latencyMs"]["samples"] = 1
        self.assertEqual(EVAL.compare_metric(now, old, *metric, True)["judgement"], "延迟样本不足 20 个")

    def test_replay_diagnostics_uses_only_sources_reporting_each_counter(self):
        metadata = [{"setupMs": 200, "schedule": {"inputFrames": 50, "detectorSubmittedFrames": 12,
                                                 "detectorStartedFrames": 10, "flowResultFrames": 22}},
                    {"schedule": {"inputFrames": 40, "detectorSubmittedFrames": 0, "flowResultFrames": 21}},
                    {"setupMs": 500}, {}]
        diagnostics = EVAL.summarize_replay_diagnostics({"predictionMetadata": record} for record in metadata)
        self.assertEqual(diagnostics, {"setupMs": {"samples": 2, "min": 200, "max": 500},
                         "sourceFrameCounts": {"detectorSubmittedFrames": {"count": 12, "sourceFrames": 90},
                                               "detectorStartedFrames": {"count": 10, "sourceFrames": 50},
                                               "flowResultFrames": {"count": 43, "sourceFrames": 90}}})

    def test_marked_failure_is_preserved_but_omitted_from_scores(self):
        try:
            from PIL import Image
            ffmpeg = EVAL.find_ffmpeg(None)
        except (ImportError, ValueError):
            self.skipTest("Install tools/tracking_eval/requirements.txt for media integration")
        with tempfile.TemporaryDirectory() as directory:
            fixtures = Path(directory) / "fixtures"
            run = Path(directory) / "run"
            write_json(fixtures / "manifest.json", {"sequences": [{"id": "good"}, {"id": "crashed"}]})
            frames = write_fixture(fixtures, "good", Image)
            write_fixture(fixtures, "crashed", Image)
            write_json(run / "predictions/step/good.json", {"schemaVersion": 1, "sequenceId": "good", "mode": "step",
                       "frames": [prediction(index) for index in range(len(frames))]})
            marker = write_failure(run, "crashed")
            with self.assertRaisesRegex(FileNotFoundError, "missing replay prediction"):
                EVAL.evaluate(fixtures, run, ffmpeg=ffmpeg)
            subprocess.run([sys.executable, str(SCRIPT), "--fixtures", str(fixtures), "--run", str(run),
                            "--ffmpeg", ffmpeg, "--allow-incomplete"], check=True, capture_output=True)
            report = EVAL.read_json(run / "evaluation/summary.json")
            mode = report["modes"]["step"]
            self.assertEqual(mode["execution"]["completed"], 1)
            self.assertEqual(mode["execution"]["requested"], 2)
            self.assertEqual(mode["metrics"]["initialLock"]["attempts"], 1)
            self.assertEqual(mode["metrics"]["selectedFrames"], 6)
            self.assertEqual(mode["metrics"]["missingPredictionFrames"], 0)
            self.assertEqual(list(mode["sequences"]), ["good"])
            self.assertTrue((run / "evaluation/replay/step/good.mp4").is_file())
            self.assertFalse((run / "evaluation/replay/step/crashed.mp4").exists())
            rendered = (run / "evaluation/summary.md").read_text()
            self.assertIn("运行成功 1/2 个场景", rendered)
            self.assertIn("../instrumentation/crashed-step.txt", rendered)
            self.assertIn("../instrumentation/crashed-step.error.json", rendered)
            complete = dict(report, modes={"step": dict(mode, execution={"completed": 2, "requested": 2, "failed": {}})})
            for current, previous in ((complete, report), (report, complete)):
                with self.assertRaisesRegex(ValueError, "cannot compare incomplete replay batches"):
                    EVAL.compare_reports(current, previous)
            marker.unlink()
            with self.assertRaisesRegex(FileNotFoundError, "missing replay prediction"):
                EVAL.evaluate(fixtures, run, ffmpeg=ffmpeg, allow_incomplete=True)

    def test_entire_failed_batch_produces_summary_without_ffmpeg_or_scores(self):
        try:
            from PIL import Image
        except ImportError:
            self.skipTest("Install tools/tracking_eval/requirements.txt for fixture loading")
        with tempfile.TemporaryDirectory() as directory:
            fixtures = Path(directory) / "fixtures"
            run = Path(directory) / "run"
            write_json(fixtures / "manifest.json", {"sequences": [{"id": "crashed"}]})
            write_fixture(fixtures, "crashed", Image)
            write_failure(run, "crashed", "realtime")
            report = EVAL.evaluate(fixtures, run, ffmpeg="missing-ffmpeg", allow_incomplete=True)
            mode = report["modes"]["realtime"]
            self.assertEqual(mode["execution"]["completed"], 0)
            self.assertEqual(mode["execution"]["requested"], 1)
            self.assertIsNone(mode["metrics"])
            self.assertEqual(mode["sequences"], {})
            rendered = (run / "evaluation/summary.md").read_text()
            self.assertIn("运行成功 0/1 个场景", rendered)
            self.assertIn("本模式没有可评分的序列", rendered)

    def test_writes_annotated_video_screenshot_and_comparison(self):
        try:
            from PIL import Image
            ffmpeg = EVAL.find_ffmpeg(None)
        except (ImportError, ValueError):
            self.skipTest("Install tools/tracking_eval/requirements.txt for media integration")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            fixtures = root / "fixtures"
            source = {"title": "Fixture photo", "author": "Test author", "license": "CC-BY-4.0",
                      "sourceUrl": "https://example.com/photo", "licenseUrl": "https://example.com/license"}
            write_json(fixtures / "manifest.json", {"sequences": [{"id": "case", "source": source}]})
            frames = write_fixture(fixtures, "case", Image)
            baseline, current = root / "baseline", root / "current"
            good = [prediction(index, latency=1) for index in range(len(frames))]
            bad = [dict(row) for row in good]
            bad[5].update(bbox=None, status="LOST", latencyMs=None)
            for run, data in ((baseline, bad), (current, good)):
                payload = {"schemaVersion": 1, "sequenceId": "case", "mode": "step", "frames": data,
                           "sourceSnapshotSha256": "a" * 64}
                if run == current:
                    payload.update(setupMs=900, schedule={"inputFrames": 6, "flowResultFrames": 3})
                write_json(run / "predictions/step/case.json", payload)
            EVAL.evaluate(fixtures, baseline, ffmpeg=ffmpeg)
            report = EVAL.evaluate(fixtures, current, baseline / "evaluation/summary.json", ffmpeg)
            self.assertTrue(report["comparison"]["sameSourceSnapshot"])
            self.assertFalse(report["comparison"]["sameBinaries"])
            self.assertIn("首帧准备 **900 ms**", (current / "evaluation/summary.md").read_text())
            self.assertIn("产生光流结果 **3/6 帧**", (current / "evaluation/summary.md").read_text())
            self.assertNotIn("首帧准备", (baseline / "evaluation/summary.md").read_text())
            video = baseline / "evaluation/replay/step/case.mp4"
            self.assertIn(b"ftyp", video.read_bytes()[:32])
            self.assertIn(b"Test author", video.read_bytes())
            subprocess.run([ffmpeg, "-v", "error", "-i", str(video), "-f", "null", "-"], check=True)
            screenshot = baseline / "evaluation/failures/step/case/000005.jpg"
            self.assertTrue(screenshot.is_file())
            self.assertIn(b"Test author", screenshot.read_bytes())
            self.assertIn("Test author", (current / "evaluation/CREDITS.md").read_text())
            rows = [json.loads(line) for line in (baseline / "evaluation/frames/step/case.jsonl").read_text().splitlines()]
            self.assertEqual(len(rows), len(frames))
            self.assertEqual(rows[-1]["screenshot"], "failures/step/case/000005.jpg")
            self.assertIsNone(report["modes"]["step"]["sequences"]["case"]["artifacts"]["failures"])
            change = report["comparison"]["modes"]["step"]["all"]["可见掉线率"]
            self.assertAlmostEqual(change["delta"], -1 / 6)
            with self.assertRaisesRegex(ValueError, "fixture SHA-256 differs"):
                EVAL.compare_reports(dict(report, fixtureSha256="different"), report)


if __name__ == "__main__":
    unittest.main()
