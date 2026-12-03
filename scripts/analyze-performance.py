#!/usr/bin/env python3
"""Summarize exported, app-clock pipeline events; does not measure presentation."""
import argparse
import csv
import hashlib
import io
import json
import math
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path


# Each metric pairs events from the same frame on the app monotonic clock.
STAGES = {
    "initialization": ("initialization_start", "initialization_end"),
    "conversion": ("conversion_start", "conversion_end"),
    "image_wrap": ("image_wrap_start", "image_wrap_end"),
    "inference": ("inference_start", "inference_end"),
    "ui_queue": ("ui_enqueue", "main_receive"),
    "guidance": ("guidance_start", "guidance_end"),
    "tracker": ("tracker_start", "tracker_end"),
    "fusion": ("fusion_start", "fusion_end"),
    "tracker_ui_queue": ("tracker_result", "main_receive"),
    "tracking_ingress_to_overlay_on_draw": ("analysis_arrival", "overlay_on_draw"),
    "detector_ingress_to_overlay_on_draw": ("analysis_arrival", "overlay_on_draw"),
    "analysis_callback_to_close": ("analysis_arrival", "analysis_close"),
    "callback_to_overlay_on_draw": ("analysis_arrival", "overlay_on_draw"),
}


TRACKING_EVENTS = {"tracking_ingress", "tracker_start", "tracker_end", "tracker_result", "tracker_update"}
DETECTOR_EVENTS = {"initialization_start", "initialization_end", "conversion_start", "conversion_end",
                   "image_wrap_start", "image_wrap_end", "inference_start", "inference_end",
                   "guidance_start", "guidance_end"}
METRIC_PATHS = {
    "analysis_callback_to_close": "detector",
    "tracking_ingress_to_overlay_on_draw": "tracking",
    "detector_ingress_to_overlay_on_draw": "detector",
}


def frame_kind(stages):
    """Infer the path from retained stage evidence; never infer a detector drop from an LK ID."""
    tracking = bool(TRACKING_EVENTS.intersection(stages))
    detection = bool(DETECTOR_EVENTS.intersection(stages))
    if tracking and detection:
        return "mixed"
    if tracking:
        return "tracking"
    if detection:
        return "detector"
    return "analysis_only"


def metric_applies(name, stages):
    path = METRIC_PATHS.get(name)
    kind = frame_kind(stages)
    if path == "tracking":
        return kind in ("tracking", "mixed")
    if path == "detector":
        return kind != "tracking"
    return True


def percentile(values, fraction):
    """Nearest-rank percentile, including n=1; empty input has no value."""
    return sorted(values)[math.ceil(len(values) * fraction) - 1] if values else None


def event_updates(frames, stage):
    values = sorted(stages[stage][0] for stages in frames.values() if len(stages.get(stage, [])) == 1)
    gaps = [(end - start) / 1_000_000 for start, end in zip(values, values[1:])]
    span_ns = values[-1] - values[0] if len(values) >= 2 else None
    return {
        "event_samples": len(values),
        "ambiguous_frames": sum(len(stages.get(stage, [])) > 1 for stages in frames.values()),
        "interval_samples": len(gaps),
        "first_event_ns": values[0] if values else None,
        "last_event_ns": values[-1] if values else None,
        "frequency_hz_between_first_and_last": ((len(values) - 1) * 1_000_000_000 / span_ns) if span_ns else None,
        "longest_between_events_ms": max(gaps) if gaps else None,
    }


def parse_events(path, content):
    frames = defaultdict(lambda: defaultdict(list))
    counters, gauges, times, nonframe_times, state_changes = {}, {}, [], [], []
    with io.StringIO(content.decode("utf-8-sig"), newline="") as source:
        reader = csv.DictReader(source)
        required = {"frame_id", "stage", "app_monotonic_ns", "detail"}
        if reader.fieldnames is None or not required.issubset(reader.fieldnames):
            raise ValueError(f"{path}: missing CSV columns")
        for line, row in enumerate(reader, 2):
            try:
                frame_id = int(row["frame_id"])
                time_ns = int(row["app_monotonic_ns"])
            except (TypeError, ValueError) as error:
                raise ValueError(f"{path}:{line}: invalid numeric field") from error
            stage, detail = row["stage"], row["detail"]
            if stage is None or detail is None or None in row:
                raise ValueError(f"{path}:{line}: malformed CSV row")
            if stage in ("counter", "gauge"):
                if frame_id != 0 or "=" not in detail:
                    raise ValueError(f"{path}:{line}: invalid {stage}")
                name, value = detail.split("=", 1)
                target = counters if stage == "counter" else gauges
                if not name or name in target or time_ns != 0:
                    raise ValueError(f"{path}:{line}: duplicate or invalid {stage}")
                try:
                    target[name] = int(value)
                except ValueError as error:
                    raise ValueError(f"{path}:{line}: invalid {stage} value") from error
                if target[name] < 0:
                    raise ValueError(f"{path}:{line}: negative {stage}")
            elif stage == "state_change":
                if frame_id < 0 or time_ns <= 0:
                    raise ValueError(f"{path}:{line}: invalid state change")
                fields = dict(part.split("=", 1) for part in detail.split(";") if "=" in part)
                if not all(key in fields for key in ("from", "to", "reason")):
                    raise ValueError(f"{path}:{line}: missing state change fields")
                state_changes.append({"frame_id": frame_id, "time_ns": time_ns,
                                      "from": fields["from"], "to": fields["to"], "reason": fields["reason"]})
                if frame_id:
                    frames[frame_id][stage].append(time_ns)
                    times.append(time_ns)
                else:
                    nonframe_times.append(time_ns)
            else:
                if frame_id <= 0 or time_ns < 0 or not stage:
                    raise ValueError(f"{path}:{line}: invalid event")
                frames[frame_id][stage].append(time_ns)
                times.append(time_ns)
    return frames, counters, gauges, times, nonframe_times, state_changes


def summarize_group(directory):
    directory = Path(directory)
    profile_path = directory / "device_profile.json"
    csv_path = directory / "pipeline_baseline.csv"
    with profile_path.open(encoding="utf-8-sig") as source:
        profile = json.load(source)
    if not isinstance(profile, dict) or not isinstance(profile.get("session"), dict):
        raise ValueError(f"{profile_path}: missing session object")
    mode = profile["session"].get("mode")
    if mode not in ("A0", "A1", "A2", "A3", "A4", "A5"):
        raise ValueError(f"{profile_path}: invalid or missing mode")
    mode_file = directory / "mode.txt"
    if mode_file.exists() and mode_file.read_text(encoding="utf-8").strip() != mode:
        raise ValueError(f"{directory}: mode.txt and device profile do not match")
    # Parse the very same bytes that were hashed, even if the file changes afterwards.
    content = csv_path.read_bytes()
    actual_hash = hashlib.sha256(content).hexdigest()
    session = profile["session"]
    if "pipelineSha256" in session:
        expected_hash = session["pipelineSha256"]
        if not isinstance(expected_hash, str) or not re.fullmatch(r"[0-9a-fA-F]{64}", expected_hash):
            raise ValueError(f"{profile_path}: invalid pipelineSha256")
        if actual_hash != expected_hash.lower():
            raise ValueError(f"{csv_path}: SHA-256 does not match device profile")
        integrity = {"status": "verified", "sha256": actual_hash}
    else:
        integrity = {"status": "unverified_missing_hash", "sha256": actual_hash,
                     "warning": "Profile has no pipelineSha256; CSV/profile pairing was not verified."}
    frames, counters, gauge_values, times, nonframe_times, state_changes = parse_events(csv_path, content)
    gauges = {}
    for key, value in gauge_values.items():
        name, separator, kind = key.rpartition(".")
        if not separator or not name or kind not in ("current", "peak"):
            raise ValueError(f"{csv_path}: invalid gauge name {key!r}")
        gauges.setdefault(name, {"current": None, "peak": None})[kind] = value
    reasons = Counter(event["reason"] for event in state_changes)
    transitions = Counter((event["from"], event["to"]) for event in state_changes)
    metrics = {}
    for name, (start, end) in STAGES.items():
        durations, incomplete, ambiguous, reversed_time = [], 0, 0, 0
        for stages in frames.values():
            if not metric_applies(name, stages):
                continue
            starts, ends = stages.get(start, []), stages.get(end, [])
            if not starts and not ends:
                continue
            if len(starts) > 1 or len(ends) > 1:
                ambiguous += 1
            elif not starts or not ends:
                incomplete += 1
            elif ends[0] < starts[0]:
                reversed_time += 1
            else:
                durations.append((ends[0] - starts[0]) / 1_000_000)
        metrics[name] = {
            "valid_samples": len(durations),
            "incomplete_frames": incomplete,
            "ambiguous_frames": ambiguous,
            "reversed_frames": reversed_time,
            "p50_ms": percentile(durations, 0.50),
            "p95_ms": percentile(durations, 0.95),
        }
    updates = {stage: event_updates(frames, stage) for stage in
               ("analysis_arrival", "inference_end", "tracker_result", "tracker_update", "fusion_end", "overlay_on_draw")}
    draw_updates = updates["overlay_on_draw"]
    return {
        "input_directory": str(directory),
        "mode": mode,
        "integrity": integrity,
        "profile": {key: profile.get(key) for key in ("capturedAtUtc", "device", "build", "session", "runtime", "cameraCharacteristics", "backend")},
        "window": {
            "app_event_start_ns": min(times) if times else None,
            "app_event_end_ns": max(times) if times else None,
            "event_count": len(times),
            "nonframe_state_change_events": len(nonframe_times),
            "observed_frame_ids": len(frames),
            "pipeline_frame_kinds": dict(sorted(Counter(frame_kind(stages) for stages in frames.values()).items())),
            "pipeline_frame_kind_note": "Classified only from retained stage evidence. LK IDs do not require detector inference or ImageProxy close events; mixed IDs are reported explicitly.",
            "ring_evicted": counters.get("ring_evicted"),
            "scope": "retained event window only; counters are cumulative since reset",
        },
        "counters": counters,
        "gauges": gauges,
        "state_changes": {
            "retained_count": len(state_changes),
            "nonframe_count": len(nonframe_times),
            "reasons": dict(sorted(reasons.items())),
            "transitions": [{"from": start, "to": end, "count": count}
                            for (start, end), count in sorted(transitions.items())],
            "scope": "retained event window only; may omit evicted changes",
        },
        "latency_ms": metrics,
        "event_updates": updates,
        "overlay_draw_updates": {
            "valid_draw_events": draw_updates["event_samples"],
            "interval_samples": draw_updates["interval_samples"],
            "first_draw_ns": draw_updates["first_event_ns"],
            "last_draw_ns": draw_updates["last_event_ns"],
            "frequency_hz_between_first_and_last_draw": draw_updates["frequency_hz_between_first_and_last"],
            "longest_between_draws_ms": draw_updates["longest_between_events_ms"],
        },
    }


def render_markdown(report):
    lines = ["# 性能采样摘要", "", "本报告仅汇总保留的应用单调时钟事件。P50/P95 使用最近秩法；缺少样本显示待测。onDraw 是绘制调用，不能证明屏幕呈现。传感器时间未与应用时钟相减。", "", "环形缓冲溢出后只分析尾部窗口；累计计数不等于窗口内样本，不能将尾部 P95 当作全程结果。帧率只在首次与末次 onDraw 之间计算，不能反映窗口首尾无更新的时间。不同组须核验场景、绑定尺寸和操作是否一致。", ""]
    for group in report["groups"]:
        window, updates = group["window"], group["overlay_draw_updates"]
        lines.extend([f"## {group['mode']} — {group['input_directory']}", "", f"帧事件数：{window['event_count']}；不同帧 ID：{window['observed_frame_ids']}；非帧状态变化：{window['nonframe_state_change_events']}；累计淘汰事件：{display(window['ring_evicted'])}。", f"应用帧事件窗口（ns）：{display(window['app_event_start_ns'])} – {display(window['app_event_end_ns'])}。", f"onDraw 有效事件：{updates['valid_draw_events']}；间隔数：{updates['interval_samples']}；首末之间更新频率：{display(updates['frequency_hz_between_first_and_last_draw'])} Hz；最长绘制间隔：{display(updates['longest_between_draws_ms'])} ms。", "", "| 阶段 | 有效样本 | 不完整 | 重复 | 倒序 | P50 ms | P95 ms |", "| --- | ---: | ---: | ---: | ---: | ---: | ---: |"])
        if group["integrity"]["status"] == "verified":
            lines.insert(len(lines) - 3, f"CSV 与画像 SHA-256 一致：`{group['integrity']['sha256']}`。")
        else:
            lines.insert(len(lines) - 3, "警示：画像缺少 pipelineSha256，CSV 与画像的配对未经校验。")
        for name, metric in group["latency_ms"].items():
            lines.append(f"| {name} | {metric['valid_samples']} | {metric['incomplete_frames']} | {metric['ambiguous_frames']} | {metric['reversed_frames']} | {display(metric['p50_ms'])} | {display(metric['p95_ms'])} |")
        lines.extend(["", "保留事件按路径识别的帧数：`" + json.dumps(window["pipeline_frame_kinds"], ensure_ascii=False) + "`。LK 帧不要求检测 inference 或 ImageProxy close；tracking_ingress 与 detector_ingress 的端到端时延分别统计。tracker_result 包含 LOST，tracker_update 仅表示输出有效位置的 TRACKING 更新。", "", "事件更新频率仅覆盖各自首末事件之间，首尾空白不计入；重复事件帧排除。", "", "| 事件 | 样本 | 间隔数 | 首次 ns | 末次 ns | 频率 Hz | 最长间隔 ms |", "| --- | ---: | ---: | ---: | ---: | ---: | ---: |"])
        for stage, metric in group["event_updates"].items():
            lines.append(f"| {stage} | {metric['event_samples']} | {metric['interval_samples']} | {display(metric['first_event_ns'])} | {display(metric['last_event_ns'])} | {display(metric['frequency_hz_between_first_and_last'])} | {display(metric['longest_between_events_ms'])} |")
        lines.extend(["", "累计计数（缺失项为未提供）：", "", "```json", json.dumps(group["counters"], ensure_ascii=False, indent=2), "```", ""])
        lines.extend(["队列等观测值（自重置以来的当前值和峰值）：", "", "```json", json.dumps(group["gauges"], ensure_ascii=False, indent=2), "```", "", "保留窗口中的状态变化（可能有淘汰）：", "", "```json", json.dumps(group["state_changes"], ensure_ascii=False, indent=2), "```", ""])
    return "\n".join(lines)


def display(value):
    if value is None:
        return "待测"
    return f"{value:.3f}" if isinstance(value, float) else str(value)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("groups", nargs="+", type=Path, help="directories containing device_profile.json and pipeline_baseline.csv")
    parser.add_argument("--output-dir", required=True, type=Path, help="directory for summary.json and summary.md")
    args = parser.parse_args()
    try:
        groups = [summarize_group(path) for path in args.groups]
        for group in groups:
            if group["integrity"]["status"] != "verified":
                print(f"Warning: {group['input_directory']}: CSV/profile pairing unverified (no pipelineSha256).", file=sys.stderr)
        report = {"schema_version": 2, "percentile_method": "nearest_rank", "groups": groups}
        args.output_dir.mkdir(parents=True, exist_ok=True)
        (args.output_dir / "summary.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (args.output_dir / "summary.md").write_text(render_markdown(report) + "\n", encoding="utf-8")
    except (OSError, ValueError, json.JSONDecodeError) as error:
        parser.exit(1, f"Analysis failed: {error}\n")


if __name__ == "__main__":
    main()
