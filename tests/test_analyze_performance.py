import csv
import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "analyze-performance.py"
SPEC = importlib.util.spec_from_file_location("analyze_performance", SCRIPT)
analysis = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(analysis)


class AnalyzePerformanceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def group(self, mode, rows):
        group = self.root / mode
        group.mkdir()
        (group / "device_profile.json").write_text(json.dumps({"session": {"mode": mode}}))
        with (group / "pipeline_baseline.csv").open("w", newline="") as output:
            writer = csv.writer(output)
            writer.writerow(["frame_id", "stage", "app_monotonic_ns", "detail"])
            writer.writerows(rows)
        return group

    def test_percentiles_and_window_gaps_exclude_incomplete_and_duplicates(self):
        group = self.group("A4", [
            (1, "analysis_arrival", 1_000_000, "sensor_timestamp_ns=900"),
            (1, "conversion_start", 2_000_000, ""),
            (1, "conversion_end", 12_000_000, ""),
            (1, "inference_end", 20_000_000, ""),
            (1, "overlay_on_draw", 51_000_000, ""),
            (2, "analysis_arrival", 101_000_000, "sensor_timestamp_ns=1000"),
            (2, "conversion_start", 102_000_000, ""),
            (2, "conversion_end", 132_000_000, ""),
            (2, "inference_end", 140_000_000, ""),
            (2, "overlay_on_draw", 251_000_000, ""),
            (3, "conversion_start", 300_000_000, ""),
            (4, "conversion_start", 400_000_000, ""),
            (4, "conversion_start", 401_000_000, ""),
            (4, "conversion_end", 410_000_000, ""),
            (0, "counter", 0, "ring_evicted=12"),
        ])
        result = analysis.summarize_group(group)
        conversion = result["latency_ms"]["conversion"]
        self.assertEqual((conversion["valid_samples"], conversion["incomplete_frames"], conversion["ambiguous_frames"]), (2, 1, 1))
        self.assertEqual((conversion["p50_ms"], conversion["p95_ms"]), (10, 30))
        self.assertEqual(result["window"]["ring_evicted"], 12)
        draws = result["overlay_draw_updates"]
        self.assertEqual(draws["frequency_hz_between_first_and_last_draw"], 5)
        self.assertEqual(draws["longest_between_draws_ms"], 200)
        arrivals = result["event_updates"]["analysis_arrival"]
        self.assertEqual((arrivals["event_samples"], arrivals["interval_samples"]), (2, 1))
        self.assertEqual((arrivals["frequency_hz_between_first_and_last"], arrivals["longest_between_events_ms"]), (10, 100))
        inference = result["event_updates"]["inference_end"]
        self.assertAlmostEqual(inference["frequency_hz_between_first_and_last"], 1000 / 120)
        self.assertEqual(inference["longest_between_events_ms"], 120)
        self.assertEqual(result["latency_ms"]["inference"]["p95_ms"], None)

    def test_multiple_groups_and_missing_draws_are_reported_without_fabricated_values(self):
        a0 = self.group("A0", [(0, "counter", 0, "ring_evicted=0")])
        a1 = self.group("A1", [(1, "analysis_arrival", 100, "sensor_timestamp_ns=7")])
        output = self.root / "report"
        subprocess.run([sys.executable, str(SCRIPT), str(a0), str(a1), "--output-dir", str(output)], check=True)
        report = json.loads((output / "summary.json").read_text())
        self.assertEqual([group["mode"] for group in report["groups"]], ["A0", "A1"])
        self.assertEqual(report["groups"][0]["integrity"]["status"], "unverified_missing_hash")
        self.assertIsNone(report["groups"][0]["overlay_draw_updates"]["frequency_hz_between_first_and_last_draw"])
        self.assertIn("不能证明屏幕呈现", (output / "summary.md").read_text())

    def test_mode_mismatch_is_rejected(self):
        group = self.group("A1", [])
        (group / "mode.txt").write_text("A2\n")
        with self.assertRaisesRegex(ValueError, "do not match"):
            analysis.summarize_group(group)

    def test_mixed_gauges_and_state_changes_keep_frame_window_separate(self):
        group = self.group("A4", [
            (0, "state_change", 50, "from=TRACKING;to=SEARCHING;reason=reset"),
            (1, "analysis_arrival", 100, "sensor_timestamp_ns=9"),
            (1, "state_change", 150, "from=SEARCHING;to=TRACKING;reason=detected"),
            (1, "analysis_close", 200, ""),
            (0, "state_change", 500, "from=TRACKING;to=SEARCHING;reason=reset"),
            (0, "counter", 0, "ring_evicted=4"),
            (0, "gauge", 0, "ui_pending.current=0"),
            (0, "gauge", 0, "ui_pending.peak=1"),
        ])
        result = analysis.summarize_group(group)
        self.assertEqual(result["gauges"]["ui_pending"], {"current": 0, "peak": 1})
        self.assertEqual(result["window"]["observed_frame_ids"], 1)
        self.assertEqual((result["window"]["app_event_start_ns"], result["window"]["app_event_end_ns"]), (100, 200))
        self.assertEqual(result["window"]["nonframe_state_change_events"], 2)
        self.assertEqual(result["state_changes"]["retained_count"], 3)
        self.assertEqual(result["state_changes"]["reasons"], {"reset": 2, "detected": 1})
        self.assertIn("ui_pending", analysis.render_markdown({"groups": [result]}))

    def test_csv_hash_mismatch_after_tampering_is_rejected(self):
        group = self.group("A4", [(1, "analysis_arrival", 100, "sensor_timestamp_ns=7")])
        csv_path = group / "pipeline_baseline.csv"
        digest = hashlib.sha256(csv_path.read_bytes()).hexdigest()
        (group / "device_profile.json").write_text(json.dumps({"session": {"mode": "A4", "pipelineSha256": digest}}))
        self.assertEqual(analysis.summarize_group(group)["integrity"]["status"], "verified")
        csv_path.write_bytes(csv_path.read_bytes() + b"\n")
        with self.assertRaisesRegex(ValueError, "SHA-256 does not match"):
            analysis.summarize_group(group)

    def test_a5_separates_tracking_and_detector_latency_without_false_missing_inference(self):
        group = self.group("A5", [
            (1, "analysis_arrival", 1_000_000, "sensor_timestamp_ns=99"),
            (1, "inference_start", 2_000_000, ""),
            (1, "inference_end", 22_000_000, ""),
            (1, "guidance_start", 23_000_000, ""),
            (1, "guidance_end", 24_000_000, ""),
            (1, "analysis_close", 25_000_000, ""),
            (1, "overlay_on_draw", 31_000_000, ""),
            (2, "analysis_arrival", 41_000_000, "sensor_timestamp_ns=99999999"),
            (2, "tracker_start", 42_000_000, ""),
            (2, "tracker_end", 46_000_000, ""),
            (2, "tracker_result", 46_100_000, "status=TRACKING"),
            (2, "tracker_update", 46_200_000, ""),
            (2, "main_receive", 48_000_000, ""),
            (2, "fusion_start", 48_100_000, ""),
            (2, "fusion_end", 49_100_000, ""),
            (2, "overlay_on_draw", 51_000_000, ""),
            (3, "analysis_arrival", 81_000_000, "sensor_timestamp_ns=999999999"),
            (3, "tracker_start", 82_000_000, ""),
            (3, "tracker_end", 88_000_000, ""),
            (3, "tracker_result", 88_100_000, "status=LOST"),
            (3, "main_receive", 89_000_000, ""),
            (3, "fusion_start", 89_100_000, ""),
            (3, "fusion_end", 90_100_000, ""),
            (3, "overlay_on_draw", 101_000_000, ""),
        ])
        result = analysis.summarize_group(group)
        metrics = result["latency_ms"]
        self.assertEqual(result["window"]["pipeline_frame_kinds"], {"detector": 1, "tracking": 2})
        self.assertEqual(metrics["inference"]["valid_samples"], 1)
        self.assertEqual(metrics["inference"]["incomplete_frames"], 0)
        self.assertEqual(metrics["analysis_callback_to_close"]["valid_samples"], 1)
        self.assertEqual(metrics["analysis_callback_to_close"]["incomplete_frames"], 0)
        self.assertEqual((metrics["tracker"]["p50_ms"], metrics["tracker"]["p95_ms"]), (4, 6))
        self.assertEqual(metrics["fusion"]["valid_samples"], 2)
        self.assertEqual(metrics["fusion"]["p95_ms"], 1)
        self.assertEqual((metrics["tracking_ingress_to_overlay_on_draw"]["p50_ms"],
                          metrics["tracking_ingress_to_overlay_on_draw"]["p95_ms"]), (10, 20))
        self.assertEqual(metrics["detector_ingress_to_overlay_on_draw"]["p95_ms"], 30)
        self.assertEqual(result["event_updates"]["tracker_result"]["event_samples"], 2)
        self.assertEqual(result["event_updates"]["tracker_update"]["event_samples"], 1)
        self.assertIn("LK 帧不要求检测", analysis.render_markdown({"groups": [result]}))

    def test_lost_and_incomplete_tracking_stages_do_not_create_fake_success_or_latency(self):
        group = self.group("A5", [
            (1, "analysis_arrival", 1_000_000, ""),
            (1, "tracker_start", 2_000_000, ""),
            (1, "tracker_result", 3_000_000, "status=LOST"),
            (2, "analysis_arrival", 5_000_000, ""),
            (2, "tracker_start", 6_000_000, ""),
            (2, "tracker_start", 7_000_000, ""),
            (2, "tracker_end", 8_000_000, ""),
            (2, "tracker_result", 8_500_000, "status=LOST"),
            (3, "analysis_arrival", 10_000_000, ""),
            (3, "tracker_start", 15_000_000, ""),
            (3, "tracker_end", 14_000_000, ""),
            (4, "analysis_arrival", 20_000_000, ""),
            (4, "tracking_ingress", 20_100_000, "waiting_for_seed"),
        ])
        result = analysis.summarize_group(group)
        tracker = result["latency_ms"]["tracker"]
        self.assertEqual((tracker["valid_samples"], tracker["incomplete_frames"],
                          tracker["ambiguous_frames"], tracker["reversed_frames"]), (0, 1, 1, 1))
        self.assertIsNone(tracker["p95_ms"])
        self.assertEqual(result["event_updates"]["tracker_update"]["event_samples"], 0)
        self.assertEqual(result["window"]["pipeline_frame_kinds"], {"tracking": 4})
        self.assertEqual(result["latency_ms"]["inference"]["incomplete_frames"], 0)
        self.assertEqual(result["latency_ms"]["analysis_callback_to_close"]["incomplete_frames"], 0)


if __name__ == "__main__":
    unittest.main()
