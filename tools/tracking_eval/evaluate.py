#!/usr/bin/env python3
"""Score and review AICamera replay predictions against the host-only reference boxes."""

import argparse
from collections import Counter
import hashlib
import json
import math
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import sys
import tempfile


SCORING_VERSION = 1
MODES = ("step", "realtime")
RULES = {
    "iouThreshold": 0.50,
    "distractorIouMargin": 0.05,
    "initialLockWindowMs": 1000,
    "confirmationFrames": 3,
    "driftFailureDiagonal": 0.05,
}
COMPARABLE_METRICS = {
    "初始锁定率": (("initialLock", "rate"), 1, .001),
    "平均 IoU": (("visibleIou", "mean"), 1, .001),
    "中心误差 P95": (("centerErrorDiagonal", "p95"), -1, .001),
    "漂移 P95": (("driftDiagonal", "p95"), -1, .001),
    "抖动 P95": (("jitterDiagonal", "p95"), -1, .001),
    "可见掉线率": (("visibleLossRate",), -1, .001),
    "可见未命中率": (("visibleMissRate",), -1, .001),
    "隐藏时活跃率": (("hiddenActiveRate",), -1, .001),
    "错误换目标次数": (("wrongTargetEpisodes",), -1, 1),
    "正确目标跟踪 ID 变化": (("identityChanges",), -1, 1),
    "缺失预测帧数": (("missingPredictionFrames",), -1, 1),
    "找回率": (("recovery", "rate"), 1, .001),
    "找回耗时 P95 (ms)": (("recovery", "timeMs", "p95"), -1, 1),
    "运行延迟 P95 (ms)": (("latencyMs", "p95"), -1, 1),
}
RUNTIME_METRIC = "运行延迟 P95 (ms)"
REPLAY_COUNTERS = {
    "detectorSubmittedFrames": "检测提交",
    "detectorStartedFrames": "检测实际启动",
    "flowResultFrames": "产生光流结果",
}


def read_json(path):
    with path.open(encoding="utf-8-sig") as source:
        return json.load(source)


def pretty_json(value):
    return json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n"


def is_number(value):
    return type(value) in (int, float) and math.isfinite(value)


def validate_box(box, where):
    if box is None:
        return box
    if (not isinstance(box, list) or len(box) != 4 or not all(map(is_number, box))
            or box[0] < -1e-5 or box[1] < -1e-5 or box[2] <= 0 or box[3] <= 0
            or box[0] + box[2] > 1 + 1e-5 or box[1] + box[3] > 1 + 1e-5):
        raise ValueError(f"{where}: expected a normalized [x, y, width, height] box")
    return box


def iou(first, second):
    if first is None or second is None:
        return 0.0
    x, y, width, height = first
    a, b, other_width, other_height = second
    overlap_x = max(0.0, min(x + width, a + other_width) - max(x, a))
    overlap_y = max(0.0, min(y + height, b + other_height) - max(y, b))
    intersection = overlap_x * overlap_y
    return min(1.0, intersection / (width * height + other_width * other_height - intersection))


def center_error(prediction, truth, size):
    width, height = size
    diagonal = math.hypot(width, height)
    return [(prediction[axis] + prediction[axis + 2] / 2 - truth[axis] - truth[axis + 2] / 2)
            * size[axis] / diagonal for axis in (0, 1)]


def distribution(samples):
    if not samples:
        return {"samples": 0, "mean": None, "p50": None, "p95": None, "max": None}
    ordered = sorted(samples)
    return {"samples": len(samples), "mean": statistics.fmean(samples),
            "p50": ordered[math.ceil(len(samples) * .5) - 1],
            "p95": ordered[math.ceil(len(samples) * .95) - 1], "max": ordered[-1]}


def score_frames(truth, predictions, tap_index, size):
    rows = []
    anchor_error = None
    locked_id = None
    for target in truth:
        index = target["frameIndex"]
        prediction = predictions.get(index)
        pred_box = prediction.get("bbox") if prediction else None
        active = bool(pred_box and prediction.get("status") == "TRACKING")
        selected = index >= tap_index
        visible = target["visible"]
        box = target["bbox"]
        overlap = iou(pred_box, box) if active else 0.0
        distractor = max((iou(pred_box, other) for other in target.get("distractorBoxes", [])), default=0.0)
        threshold = RULES["iouThreshold"]
        wrong = selected and active and distractor >= threshold and (
            not visible or distractor > overlap + RULES["distractorIouMargin"])
        matched = selected and visible and active and overlap >= threshold and not wrong
        row = {
            "frameIndex": index, "timestampMs": target["timestampMs"], "selected": selected,
            "truth": target, "prediction": prediction, "active": active, "matched": matched,
            "iou": overlap if selected and visible else None,
            "distractorIou": distractor if selected and active else None, "wrongTarget": wrong,
            "centerErrorDiagonal": None, "centerErrorVector": None, "driftDiagonal": None,
            "jitterDiagonal": None, "identityChanged": False, "failureReasons": [],
        }
        if selected and visible and active:
            error = center_error(pred_box, box, size)
            row["centerErrorVector"] = error
            row["centerErrorDiagonal"] = math.hypot(*error)
            if anchor_error is None and matched:
                anchor_error = error
            if anchor_error is not None and not wrong:
                row["driftDiagonal"] = math.dist(error, anchor_error)
        if matched and prediction.get("trackId") is not None:
            track_id = prediction["trackId"]
            row["identityChanged"] = locked_id is not None and locked_id != track_id
            locked_id = track_id
        if selected:
            if not prediction:
                row["failureReasons"].append("missing_prediction")
            if wrong:
                row["failureReasons"].append("wrong_target")
            if visible and not active:
                row["failureReasons"].append("visible_lost")
            if visible and active and not matched and not wrong:
                row["failureReasons"].append("poor_overlap")
            if not visible and active:
                row["failureReasons"].append("active_while_hidden")
            if row["identityChanged"]:
                row["failureReasons"].append("identity_changed")
            if (row["driftDiagonal"] is not None
                    and row["driftDiagonal"] > RULES["driftFailureDiagonal"]):
                row["failureReasons"].append("drift")
        rows.append(row)

    # Interpolate the neighboring error vectors at the actual middle timestamp.
    # This removes real target movement and constant-velocity error from the jitter sample.
    for before, middle, after in zip(rows, rows[1:], rows[2:]):
        if not all(row["matched"] for row in (before, middle, after)):
            continue
        if middle["identityChanged"] or after["identityChanged"]:
            continue
        elapsed = (middle["timestampMs"] - before["timestampMs"]) / (after["timestampMs"] - before["timestampMs"])
        expected = [start + elapsed * (end - start) for start, end in
                    zip(before["centerErrorVector"], after["centerErrorVector"])]
        middle["jitterDiagonal"] = math.dist(middle["centerErrorVector"], expected)
    return rows


def lock_events(rows, tap_index):
    tap_time = rows[tap_index]["timestampMs"]
    confirmation = RULES["confirmationFrames"]
    initial = {"success": False, "timeMs": None, "confirmationFrame": None}
    recoveries = []
    consecutive = 0
    ever_locked = False
    break_index = None
    for row in rows[tap_index:]:
        index = row["frameIndex"]
        time = row["timestampMs"]
        visible = row["truth"]["visible"]
        # An interrupted visible window is an unresolved attempt. A later reappearance
        # opens its own opportunity with its own start timestamp.
        if not visible and break_index is not None:
            recoveries.append({"startFrame": break_index, "confirmationFrame": None, "timeMs": None})
            break_index = None
        if ever_locked and visible and break_index is None and (
                index == tap_index or not rows[index - 1]["matched"] or not row["matched"]):
            break_index = index
        consecutive = consecutive + 1 if row["matched"] else 0
        if consecutive != confirmation:
            continue
        if not ever_locked:
            ever_locked = True
            if time - tap_time <= RULES["initialLockWindowMs"]:
                initial = {"success": True, "timeMs": time - tap_time, "confirmationFrame": index}
        elif break_index is not None:
            recoveries.append({"startFrame": break_index, "confirmationFrame": index,
                               "timeMs": time - rows[break_index]["timestampMs"]})
            break_index = None
    if break_index is not None:
        recoveries.append({"startFrame": break_index, "confirmationFrame": None, "timeMs": None})
    return initial, recoveries


def ratio(count, total):
    return count / total if total else None


def summarize(sequences):
    rows = [row for sequence in sequences for row in sequence["rows"] if row["selected"]]
    visible = [row for row in rows if row["truth"]["visible"]]
    hidden = len(rows) - len(visible)
    locks = [sequence["initial"]["timeMs"] for sequence in sequences if sequence["initial"]["success"]]
    recoveries = [event for sequence in sequences for event in sequence["recoveries"]]
    recovered = [event["timeMs"] for event in recoveries if event["timeMs"] is not None]
    predictions = [row["prediction"] for row in rows if row["prediction"] is not None]
    latencies = [prediction["latencyMs"] for prediction in predictions if prediction.get("latencyMs") is not None]
    scheduling = [prediction["scheduleDropped"] for prediction in predictions
                  if type(prediction.get("scheduleDropped")) is bool]
    wrong_episodes = 0
    for sequence in sequences:
        previous_wrong = False
        for row in sequence["rows"]:
            wrong_episodes += row["wrongTarget"] and not previous_wrong
            previous_wrong = row["wrongTarget"]
    return {
        "selectedFrames": len(rows), "visibleFrames": len(visible), "hiddenFrames": hidden,
        "missingPredictionFrames": len(rows) - len(predictions),
        "scheduler": {"reportedFrames": len(scheduling), "droppedFrames": sum(scheduling)},
        "initialLock": {"successes": len(locks), "attempts": len(sequences),
                        "rate": ratio(len(locks), len(sequences)), "timeMs": distribution(locks)},
        "visibleIou": distribution([row["iou"] for row in visible]),
        "centerErrorDiagonal": distribution([row["centerErrorDiagonal"] for row in visible
                                             if row["centerErrorDiagonal"] is not None]),
        "driftDiagonal": distribution([row["driftDiagonal"] for row in visible if row["driftDiagonal"] is not None]),
        "jitterDiagonal": distribution([row["jitterDiagonal"] for row in visible if row["jitterDiagonal"] is not None]),
        "visibleLossRate": ratio(sum(not row["active"] for row in visible), len(visible)),
        "visibleMissRate": ratio(sum(not row["matched"] for row in visible), len(visible)),
        "hiddenActiveRate": ratio(sum(row["active"] and not row["truth"]["visible"] for row in rows), hidden),
        "wrongTargetFrames": sum(row["wrongTarget"] for row in rows), "wrongTargetEpisodes": wrong_episodes,
        "identityChanges": sum(row["identityChanged"] for row in rows),
        "recovery": {"successes": len(recovered), "attempts": len(recoveries),
                     "rate": ratio(len(recovered), len(recoveries)), "timeMs": distribution(recovered)},
        "latencyMs": distribution(latencies),
        "failureFrames": sum(bool(row["failureReasons"]) for row in rows),
        "failureCounts": dict(Counter(reason for row in rows for reason in row["failureReasons"])),
    }


def summarize_replay_diagnostics(sequences):
    setups = []
    counters = {key: {"count": 0, "sourceFrames": 0} for key in REPLAY_COUNTERS}
    for sequence in sequences:
        metadata = sequence["predictionMetadata"]
        setup = metadata.get("setupMs")
        if is_number(setup) and setup >= 0:
            setups.append(setup)
        schedule = metadata.get("schedule")
        if not isinstance(schedule, dict):
            continue
        source_frames = schedule.get("inputFrames")
        if type(source_frames) is not int or source_frames <= 0:
            continue
        for key, total in counters.items():
            count = schedule.get(key)
            if type(count) is int and 0 <= count <= source_frames:
                total["count"] += count
                total["sourceFrames"] += source_frames
    return {"setupMs": {"samples": len(setups), "min": min(setups, default=None), "max": max(setups, default=None)},
            "sourceFrameCounts": {key: total for key, total in counters.items() if total["sourceFrames"]}}


def load_fixtures(fixtures, Image):
    index = read_json(fixtures / "manifest.json")
    if not isinstance(index.get("sequences"), list) or not index["sequences"]:
        raise ValueError("fixture manifest has no sequences")
    seen = set()
    for entry in index["sequences"]:
        identifier = entry["id"]
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*", identifier) or identifier in seen:
            raise ValueError(f"invalid or repeated sequence id: {identifier}")
        seen.add(identifier)
        input_dir = (fixtures / identifier / "input").resolve()
        manifest = read_json(input_dir / "manifest.json")
        truth = read_json(input_dir.parent / "truth.json")
        if manifest.get("sequenceId") != identifier or truth.get("sequenceId") != identifier:
            raise ValueError(f"{identifier}: sequence ids do not match")
        fps, frames, targets = manifest["fps"], manifest["frames"], truth["frames"]
        if not is_number(fps) or fps <= 0 or not frames or len(frames) != len(targets):
            raise ValueError(f"{identifier}: invalid fps or frame count")
        tap = manifest["tap"]
        tap_index = tap["frameIndex"]
        if type(tap_index) is not int or not 0 <= tap_index < len(frames) or not all(
                is_number(tap.get(axis)) and 0 <= tap[axis] <= 1 for axis in ("x", "y")):
            raise ValueError(f"{identifier}: invalid tap")
        files, hashes = [], []
        last_timestamp = -1.0
        for frame_index, (source, target) in enumerate(zip(frames, targets)):
            timestamp = source["timestampMs"]
            if (not is_number(timestamp) or timestamp < 0 or timestamp <= last_timestamp
                    or target.get("frameIndex") != frame_index or target.get("timestampMs") != timestamp):
                raise ValueError(f"{identifier}: input/ground truth mismatch at frame {frame_index}")
            last_timestamp = timestamp
            frame = (input_dir / source["path"]).resolve()
            if not frame.is_relative_to(input_dir):
                raise ValueError(f"{identifier}: frame path outside input directory")
            files.append(frame)
            hashes.append(hashlib.sha256(frame.read_bytes()).hexdigest())
            box = validate_box(target["bbox"], f"{identifier}:{frame_index}:truth")
            if type(target["visible"]) is not bool or (target["visible"] and box is None):
                raise ValueError(f"{identifier}:{frame_index}: visible truth needs a box")
            for distractor in target.get("distractorBoxes", []):
                if distractor is None:
                    raise ValueError(f"{identifier}:{frame_index}: distractor needs a box")
                validate_box(distractor, f"{identifier}:{frame_index}:distractor")
        if not targets[tap_index]["visible"]:
            raise ValueError(f"{identifier}: tap frame must have visible ground truth")
        with Image.open(files[0]) as first:
            size = first.size
        canonical = json.dumps([manifest, truth, hashes], sort_keys=True, separators=(",", ":"), allow_nan=False)
        yield {"id": identifier, "scenario": truth.get("scenario", entry.get("scenario", identifier)),
               "fps": fps, "size": size, "tap": tap, "files": files, "truth": targets,
               "targetKind": truth.get("targetKind"), "expectedLabel": truth.get("expectedLabel"),
               "sha256": hashlib.sha256(canonical.encode()).hexdigest(), "source": entry.get("source")}


def detector_recognition(rows, expected_label):
    """Score same-frame detector outputs on visible annotated targets, independently of LK updates."""
    if not expected_label:
        return None
    labels = {}
    observed = hits = 0
    for row in rows:
        detections = (row["prediction"] or {}).get("detections")
        truth = row["truth"]
        if detections is None or not truth["visible"]:
            continue
        observed += 1
        best = max(detections, key=lambda d: iou(d["bbox"], truth["bbox"]), default=None)
        if best and iou(best["bbox"], truth["bbox"]) >= RULES["iouThreshold"]:
            label = best["label"]
            labels[label] = labels.get(label, 0) + 1
            hits += label == expected_label
    return {"expectedLabel": expected_label, "observedDetectorFrames": observed,
            "matchedExpectedLabel": hits, "labelsAtTarget": labels,
            "recall": hits / observed if observed else None}


def load_predictions(path, fixture, mode):
    raw = read_json(path)
    if raw.get("schemaVersion") != 1 or raw.get("sequenceId") != fixture["id"] or raw.get("mode") != mode:
        raise ValueError(f"{path}: prediction schema, sequence or mode mismatch")
    predictions = {}
    for row in raw["frames"]:
        index = row["frameIndex"]
        if (type(index) is not int or not 0 <= index < len(fixture["truth"]) or index in predictions
                or row.get("timestampMs") != fixture["truth"][index]["timestampMs"]):
            raise ValueError(f"{path}: invalid/repeated frame or timestamp, frame {index}")
        validate_box(row["bbox"], f"{path}:{index}")
        if not isinstance(row.get("status"), str) or not row["status"]:
            raise ValueError(f"{path}:{index}: missing tracking status")
        latency = row.get("latencyMs")
        if latency is not None and (not is_number(latency) or latency < 0):
            raise ValueError(f"{path}:{index}: invalid latency")
        predictions[index] = row
    return {key: value for key, value in raw.items() if key != "frames"}, predictions


def find_ffmpeg(override):
    if override:
        return override
    command = shutil.which("ffmpeg")
    if command:
        return command
    try:
        import imageio_ffmpeg
    except ImportError as error:
        raise ValueError("FFmpeg is unavailable. Install ffmpeg or imageio-ffmpeg, or pass --ffmpeg.") from error
    return imageio_ffmpeg.get_ffmpeg_exe()


def review_line_height(width):
    return max(11, min(20, width // 28)) + 5


def draw_frame(image, row, tap, Image, ImageDraw, ImageFont):
    draw = ImageDraw.Draw(image)
    width, height = image.size
    line_height = review_line_height(width)
    font = ImageFont.load_default(size=line_height - 5)
    truth = row["truth"]
    prediction = row["prediction"] or {}

    def draw_box(box, color, stroke):
        if box is None:
            return
        x, y, w, h = box
        left = min(width - 1, max(0, int(x * width)))
        top = min(height - 1, max(0, int(y * height)))
        right = min(width - 1, math.ceil((x + w) * width) - 1)
        bottom = min(height - 1, math.ceil((y + h) * height) - 1)
        draw.rectangle((left, top, max(left, right), max(top, bottom)),
                       outline=color, width=stroke)

    for box in truth.get("distractorBoxes", []):
        draw_box(box, "#ffc24b", 2)
    draw_box(truth["bbox"], "#42e086" if truth["visible"] else "#7e8993", 3)
    draw_box(prediction.get("bbox"), "#fa6177", 2)
    if row["frameIndex"] == tap["frameIndex"]:
        x, y = tap["x"] * width, tap["y"] * height
        draw.ellipse((x - 6, y - 6, x + 6, y + 6), outline="white", width=2)
    status = prediction.get("status", "MISSING")
    track_id = prediction.get("trackId")
    overlap = f"{row['iou']:.2f}" if row["iou"] is not None else "--"
    top = f"#{row['frameIndex']}  {row['timestampMs']} ms  {status}  id={track_id}  IoU={overlap}"
    bottom = ", ".join(row["failureReasons"]) or ("match" if row["matched"] else "")
    plan = prediction.get("cloud") or prediction.get("deviceComposition")
    if plan:
        center, rect = plan["virtualCenter"], plan["cropRect"]
        if center is not None and rect is not None:
            draw_box((rect[0], rect[1], rect[2]-rect[0], rect[3]-rect[1]), "#60d8ff", 2)
            cx, cy = center[0] * width, center[1] * height
            draw.ellipse((cx-10, cy-10, cx+10, cy+10), outline="#51f4e3", width=3)
            px, py = plan["reticle"][0] * width, plan["reticle"][1] * height
            draw.ellipse((px-4, py-4, px+4, py+4), fill="white", outline="black")
        target = plan.get("targetZoom")
        target_label = "--" if target is None else f"{target:.2f}x"
        bottom = f"{plan['phase']}  {plan['actualZoom']:.2f}x / {target_label}  {plan['pauseReason'] or ''}"
    detections = prediction.get("detections")
    if detections is not None and truth["visible"]:
        detected = max(detections, key=lambda d: iou(d["bbox"], truth["bbox"]), default=None)
        if detected and iou(detected["bbox"], truth["bbox"]) >= RULES["iouThreshold"]:
            top += f"  Detector: {detected['label']} {detected['score']:.2f}"
        else:
            top += "  Detector: no match at target"
    output = Image.new("RGB", (width, height + 3 * line_height), "#131c25")
    output.paste(image, (0, 2 * line_height))
    draw = ImageDraw.Draw(output)
    draw.text((4, 2), top, font=font, fill="white")
    draw.text((4, line_height), "GT green/gray   Prediction pink   Distractors yellow", font=font, fill="#dce5ed")
    if bottom:
        draw.text((4, height + 2 * line_height), bottom, font=font, fill="white")
    return output


def media_credit(fixture):
    source = fixture["source"]
    if not source:
        return ""
    fields = ("title", "author", "sourceUrl", "license", "licenseUrl")
    credit = " | ".join(str(source[key]) for key in fields if source.get(key))
    return f"{credit} | Adapted for AICamera with viewport crops, resizing, replay annotations and occlusion overlays where applicable."


def write_credits(output, fixtures):
    lines = ["# 素材来源与许可", "",
             "回放素材以真实照片为底图，按各场景设定裁切、缩放并保存为连续帧。部分场景加入裁切窗口抖动或遮挡块。回放视频和失败帧叠加真值框、预测框与状态。", ""]
    for fixture in fixtures:
        source = fixture["source"]
        if not source:
            continue
        title = source.get("title", fixture["id"])
        author = source.get("author", "未登记")
        license_name = source.get("license", "未登记")
        links = []
        for field, label in (("sourceUrl", "原图出处"), ("licenseUrl", "许可条款")):
            if source.get(field):
                links.append(f"[{label}]({source[field]})")
        lines.append(f"- `{fixture['id']}`，{title}，{author}，{license_name}。 {' · '.join(links)}")
    (output / "CREDITS.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def write_review(output, fixture, mode, rows, ffmpeg, Image, ImageDraw, ImageFont):
    identifier = fixture["id"]
    trace = output / "frames" / mode / f"{identifier}.jsonl"
    trace.parent.mkdir(parents=True, exist_ok=True)
    replay = output / "replay" / mode / f"{identifier}.mp4"
    replay.parent.mkdir(parents=True, exist_ok=True)
    failures = output / "failures" / mode / identifier
    width, height = fixture["size"]
    annotated_height = height + 3 * review_line_height(width)
    credit = media_credit(fixture)
    metadata = ["-metadata", f"comment={credit}"] if credit else []
    command = [ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-f", "rawvideo", "-pixel_format", "rgb24",
               "-video_size", f"{width}x{annotated_height}", "-framerate", str(fixture["fps"]), "-i", "pipe:0",
               "-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2", "-an", "-c:v", "libx264", "-preset", "fast",
               "-crf", "20", "-pix_fmt", "yuv420p", "-movflags", "+faststart", *metadata, str(replay.resolve())]
    with trace.open("w", encoding="utf-8") as log, tempfile.TemporaryFile() as ffmpeg_errors:
        with subprocess.Popen(command, stdin=subprocess.PIPE, stderr=ffmpeg_errors) as process:
            try:
                for source, row in zip(fixture["files"], rows):
                    with Image.open(source) as original:
                        if original.size != (width, height):
                            raise ValueError(f"{source}: inconsistent image size in sequence")
                        image = original.convert("RGB")
                    image = draw_frame(image, row, fixture["tap"], Image, ImageDraw, ImageFont)
                    if row["failureReasons"]:
                        failures.mkdir(parents=True, exist_ok=True)
                        screenshot = failures / f"{row['frameIndex']:06d}.jpg"
                        image.save(screenshot, quality=87, comment=credit.encode("utf-8"))
                        row["screenshot"] = screenshot.relative_to(output).as_posix()
                    log.write(json.dumps(row, ensure_ascii=False, allow_nan=False) + "\n")
                    process.stdin.write(image.tobytes())
            except BrokenPipeError:
                pass
            finally:
                process.stdin.close()
            if process.wait() != 0:
                ffmpeg_errors.seek(0)
                raise ValueError(f"{identifier}: FFmpeg failed: {ffmpeg_errors.read().decode(errors='replace').strip()}")
    return {"replay": replay.relative_to(output).as_posix(), "frames": trace.relative_to(output).as_posix(),
            "failures": failures.relative_to(output).as_posix() if failures.exists() else None}


def metric_at(metrics, path):
    for key in path:
        metrics = metrics[key]
    return metrics


def check_baseline(current, previous):
    for report in (current, previous):
        if any(group.get("execution", {}).get("failed") for group in report.get("modes", {}).values()):
            raise ValueError("cannot compare incomplete replay batches")
    if previous.get("scoringVersion") != current["scoringVersion"] or previous.get("rules") != current["rules"]:
        raise ValueError("baseline has different scoring rules")
    if previous.get("fixtureSha256") != current["fixtureSha256"]:
        raise ValueError("baseline fixture SHA-256 differs")
    if set(previous.get("modes", {})) != set(current["modes"]):
        raise ValueError("baseline has different replay modes")
    current_run = current.get("run", {})
    baseline_run = previous.get("run", {})
    verified_device = True
    for field in ("device", "fingerprint"):
        if not current_run.get(field) or not baseline_run.get(field):
            verified_device = False
        elif current_run[field] != baseline_run[field]:
            raise ValueError(f"baseline and current {field} differ")
    device_id = "deviceIdSha256"
    if current_run.get(device_id) and baseline_run.get(device_id) and current_run[device_id] != baseline_run[device_id]:
        raise ValueError("baseline and current were measured on different physical devices")
    return verified_device


def compare_metric(now, old, path, direction, tolerance, verified_device):
    present, baseline = metric_at(now, path), metric_at(old, path)
    delta = present - baseline if present is not None and baseline is not None else None
    judgement = "样本不足"
    if path[0] == "latencyMs" and not verified_device:
        judgement, delta = "设备信息未核验", None
    elif path[0] == "latencyMs" and min(now["latencyMs"]["samples"], old["latencyMs"]["samples"]) < 20:
        judgement = "延迟样本不足 20 个"
    elif path[0] == "recovery" and now["recovery"]["attempts"] != old["recovery"]["attempts"]:
        judgement = "找回机会数变化"
    elif path[-1] == "p95" and (metric_at(now, path[:-1])["samples"] != metric_at(old, path[:-1])["samples"]):
        judgement = "有效样本数变化"
    elif delta is not None:
        if abs(delta) < tolerance:
            judgement = "持平"
        else:
            judgement = "更好" if delta * direction > 0 else "更差"
    return {"baseline": baseline, "current": present, "delta": delta, "judgement": judgement}


def describe_comparison(changes):
    quality = {metric["judgement"] for title, metric in changes.items() if title != RUNTIME_METRIC}
    latency = changes[RUNTIME_METRIC]["judgement"]
    if {"更好", "更差"}.issubset(quality):
        return f"质量指标有取舍，运行延迟{latency}"
    if "更好" in quality:
        quality_label = "更好"
    elif "更差" in quality:
        quality_label = "更差"
    else:
        quality_label = "持平" if "持平" in quality else "证据不足"
    if {quality_label, latency} == {"更好", "更差"}:
        return f"质量{quality_label}，运行性能{latency}，存在取舍"
    return f"质量{quality_label}，运行延迟{latency}"


def compare_reports(current, previous):
    verified_device = check_baseline(current, previous)
    compared = {}
    for mode, group in current["modes"].items():
        old_group = previous["modes"][mode]
        pairs = [("all", group["metrics"], old_group["metrics"])]
        pairs.extend((key, data["metrics"], old_group["sequences"][key]["metrics"])
                     for key, data in group["sequences"].items())
        compared[mode] = {}
        for key, now, old in pairs:
            compared[mode][key] = {}
            for title, (path, direction, tolerance) in COMPARABLE_METRICS.items():
                compared[mode][key][title] = compare_metric(now, old, path, direction, tolerance, verified_device)
    return compared


def source_snapshot(report):
    snapshots = {seq.get("predictionMetadata", {}).get("sourceSnapshotSha256")
                 for group in report["modes"].values() for seq in group["sequences"].values()}
    return snapshots.pop() if len(snapshots) == 1 else None


def render_markdown(report):
    def fmt(value, suffix=""):
        return "—" if value is None else f"{value:.3f}{suffix}"

    def pct(value):
        return "—" if value is None else f"{value:.1%}"

    lines = ["# AICamera 跟踪回放评测", "", f"素材指纹 `{report['fixtureSha256']}` · 评测规则 v{SCORING_VERSION} · [素材来源与许可](CREDITS.md)", "",
             "`step` 逐帧等待处理，`realtime` 按素材时间推进。两种模式分别统计。", ""]
    run = report.get("run", {})
    if run.get("device") or run.get("appSha256"):
        lines += [f"设备 `{run.get('device', '未记录')}` · APK SHA-256 `{run.get('appSha256', '未记录')}`", ""]
    for mode, group in report["modes"].items():
        lines += [f"## {mode}", ""]
        execution = group.get("execution")
        if execution:
            total_sequences = execution["requested"]
            success_count = execution["completed"]
            lines += [f"**运行成功 {success_count}/{total_sequences} 个场景。** 评分统计覆盖这些成功序列。", ""]
            if execution["failed"]:
                for identifier, failure in execution["failed"].items():
                    links = [f"[失败记录](../{failure['marker']})"]
                    if failure["log"]:
                        links.insert(0, f"[运行日志](../{failure['log']})")
                    lines.append(f"- `{identifier}` {failure['scenario']}，运行失败。 {' · '.join(links)}")
                lines.append("")
        total = group["metrics"]
        if total is None:
            lines += ["本模式没有可评分的序列。", ""]
            continue
        scheduling = total["scheduler"]
        drops = f"调度主动跳过 {scheduling['droppedFrames']}/{scheduling['reportedFrames']} 帧。" if scheduling["reportedFrames"] else ""
        lines += [f"点选后 {total['selectedFrames']} 帧，可见 {total['visibleFrames']} 帧，隐藏 {total['hiddenFrames']} 帧，"
                  f"缺失预测记录 {total['missingPredictionFrames']} 帧。{drops}延迟有效样本 {total['latencyMs']['samples']} 个。", ""]
        diagnostics = group.get("replayDiagnostics", {})
        setup = diagnostics.get("setupMs", {})
        first_frame = []
        if setup.get("samples"):
            elapsed = f"{setup['min']:.0f}–{setup['max']:.0f}" if setup["min"] != setup["max"] else f"{setup['min']:.0f}"
            first_frame.append(f"首帧准备 **{elapsed} ms**（{setup['samples']} 个场景）。")
        for key, counts in diagnostics.get("sourceFrameCounts", {}).items():
            first_frame.append(f"{REPLAY_COUNTERS[key]} **{counts['count']}/{counts['sourceFrames']} 帧**。")
        if first_frame:
            lines.extend((" ".join(first_frame), ""))
        lines += ["| 素材 | 初锁 | IoU 均值 | 中心误差 P95 | 漂移 P95 | 抖动 P95 | 掉线率 | 换错 | 找回 | 延迟 P95 |",
                  "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- | ---: |"]
        for name, metrics in [("合计", group["metrics"]), *[(key, value["metrics"]) for key, value in group["sequences"].items()]]:
            lock, recovery = metrics["initialLock"], metrics["recovery"]
            recovered = f"{recovery['successes']}/{recovery['attempts']}，{fmt(recovery['timeMs']['p95'], ' ms')}"
            lines.append(f"| {name} | {lock['successes']}/{lock['attempts']} | {fmt(metrics['visibleIou']['mean'])} | "
                         f"{pct(metrics['centerErrorDiagonal']['p95'])} | {pct(metrics['driftDiagonal']['p95'])} | "
                         f"{pct(metrics['jitterDiagonal']['p95'])} | {pct(metrics['visibleLossRate'])} | "
                         f"{metrics['wrongTargetEpisodes']} | {recovered} | {fmt(metrics['latencyMs']['p95'], ' ms')} |")
        lines.append("")
        for key, value in group["sequences"].items():
            metadata = value.get("predictionMetadata", {})
            plan = metadata.get("deviceComposition") or metadata.get("cloud") or {}
            geometry = plan.get("geometryScore", {})
            if geometry.get("finalPhase"):
                lines.append(f"- `{key}` 有 {geometry['projectedFrames']} 帧显示计划取景框，"
                             f"{geometry['alignedFrames']} 帧达到拍摄条件，末帧状态为 `{geometry['finalPhase']}`。")
            recognition = value.get("recognition")
            if recognition and recognition["observedDetectorFrames"]:
                lines.append(f"- `{key}` 在主体可见且检测器输出的 {recognition['observedDetectorFrames']} 帧中，"
                             f"{recognition['matchedExpectedLabel']} 帧框住目标并识别为 `{recognition['expectedLabel']}`。")
            assets = value["artifacts"]
            links = f"[回放]({assets['replay']}) · [逐帧日志]({assets['frames']})"
            if assets["failures"]:
                links += f" · [失败帧]({assets['failures']}/)"
            lines.append(f"- `{key}` {value['scenario']}，{value['metrics']['failureFrames']} 帧标出失败原因。 {links}")
        lines.append("")
    if "comparison" in report:
        lines += ["## 与基准比较", "",
                  "差值为本次减去基准。判断仅用于同套样本的工程回归，逐场景数值和样本量见 [summary.json](summary.json)。", ""]
        baseline_sha = report["comparison"].get("baselineApkSha256")
        if baseline_sha:
            lines += [f"基准 APK SHA-256 `{baseline_sha}`", ""]
        comparison = report["comparison"]
        repeat = comparison.get("sameBinaries") or comparison.get("sameSourceSnapshot")
        if comparison.get("sameBinaries"):
            lines += ["本批次使用相同的应用和仪器 APK。两次测量间的数值差用于观察复测波动。", ""]
        elif comparison.get("sameSourceSnapshot"):
            lines += ["两批次的 Android 源码快照相同。本表列出相同源码下的测量差值。", ""]
        for mode, group in report["comparison"]["modes"].items():
            verdict = "复测结果" if repeat else describe_comparison(group["all"])
            lines += [f"### {mode}", "", verdict, "",
                      "| 指标 | 基准 | 本次 | 差值 | 判断 |", "| --- | ---: | ---: | ---: | --- |"]
            for title, values in group["all"].items():
                lines.append(f"| {title} | {fmt(values['baseline'])} | {fmt(values['current'])} | "
                             f"{fmt(values['delta'])} | {values['judgement']} |")
            lines.append("")
    lines += ["## 口径", "",
              "- 点选后的可见帧参与 IoU 和掉线统计。无有效跟踪时 IoU 记 0，低 IoU 的活跃框另计为可见未命中。",
              "- 初锁需在点选后 1000 ms 内连续 3 帧正确。正确指 TRACKING 且 IoU ≥ 0.50，明显更贴近干扰物的框计为错误目标。",
              "- 找回在初锁确认后计量。从第一次可见未命中或目标重现计至连续 3 帧正确，评测窗口内未完成的机会单列。",
              "- 中心误差用画面对角线归一化。漂移是当前中心残差相对首次正确预测残差的偏离。抖动是连续正确帧中点残差相对邻帧线性插值的偏离。",
              "- 干扰物 IoU ≥ 0.50 且领先真值 IoU 超过 0.05 的框计为换错目标。隐藏期间仅需满足干扰物 IoU 门槛。连续错误帧合并成一次事件。正确目标上的 ID 变化及隐藏期仍声明跟踪的比例单列。",
              "- 运行延迟从输入进入设备分析到新的融合状态可用。— 表示该项没有样本。延迟方向判断要求设备型号与系统指纹相同、有效样本数相同且各不少于 20 个。",
              "- 对比中比例、IoU 和对角线误差的差值小于 0.001、耗时差小于 1 ms 时视为持平。", ""]
    return "\n".join(lines)


def plan_replay_inputs(run_dir, fixtures, requested_modes, allow_incomplete):
    def error_marker(identifier, mode):
        return run_dir / "instrumentation" / f"{identifier}-{mode}.error.json"

    modes = [mode for mode in MODES if mode in requested_modes or (run_dir / "predictions" / mode).is_dir()
             or (allow_incomplete and any(error_marker(item["id"], mode).is_file() for item in fixtures))]
    if not modes:
        raise ValueError(f"{run_dir}: no replay modes with predictions or permitted failure markers")
    inputs = {}
    for mode in modes:
        completed = []
        failed = {}
        for fixture in fixtures:
            identifier = fixture["id"]
            path = run_dir / "predictions" / mode / f"{identifier}.json"
            if path.is_file():
                completed.append((fixture, path))
                continue
            marker = error_marker(identifier, mode)
            if not allow_incomplete or not marker.is_file():
                raise FileNotFoundError(f"missing replay prediction: {path}")
            failure = read_json(marker)
            if not isinstance(failure, dict) or failure.get("sequenceId") != identifier or failure.get("mode") != mode:
                raise ValueError(f"{marker}: failure marker sequence or mode mismatch")
            log = marker.with_suffix("").with_suffix(".txt")
            failed[identifier] = {"scenario": fixture["scenario"], "marker": marker.relative_to(run_dir).as_posix(),
                                  "log": log.relative_to(run_dir).as_posix() if log.is_file() else None}
        inputs[mode] = completed, {"requested": len(fixtures), "completed": len(completed), "failed": failed}
    return inputs


def evaluate(fixtures_dir, run_dir, baseline_dir=None, ffmpeg=None, allow_incomplete=False):
    try:
        from PIL import Image, ImageDraw, ImageFont
    except ImportError as error:
        raise ValueError("Pillow is required. Install tools/tracking_eval/requirements.txt.") from error
    fixtures = list(load_fixtures(fixtures_dir, Image))
    report = {"scoringVersion": SCORING_VERSION, "rules": RULES,
              "fixtureSha256": hashlib.sha256("\n".join(item["sha256"] for item in fixtures).encode()).hexdigest(),
              "modes": {}}
    run = {}
    if (run_dir / "run.json").is_file():
        run = read_json(run_dir / "run.json")
        relevant = ("device", "fingerprint", "appSha256", "testSha256", "buildDirectory", "startedUtc")
        report["run"] = {key: run[key] for key in relevant if key in run}
        if run.get("serial"):
            report["run"]["deviceIdSha256"] = hashlib.sha256(str(run["serial"]).encode()).hexdigest()
    inputs = plan_replay_inputs(run_dir, fixtures, run.get("modes", []), allow_incomplete)
    baseline = None
    if baseline_dir is not None:
        baseline_file = baseline_dir / "evaluation" / "summary.json" if baseline_dir.is_dir() else baseline_dir
        baseline = read_json(baseline_file)
    if baseline is not None:
        check_baseline(dict(report, modes={mode: {"execution": execution} for mode, (_, execution) in inputs.items()}), baseline)
    if any(completed for completed, _ in inputs.values()):
        ffmpeg = find_ffmpeg(ffmpeg)
    with tempfile.TemporaryDirectory(prefix=".evaluate-", dir=run_dir) as temp:
        work = Path(temp) / "evaluation"
        work.mkdir()
        for mode, (completed, execution) in inputs.items():
            sequences = {}
            scored = []
            for fixture, path in completed:
                identifier = fixture["id"]
                metadata, predictions = load_predictions(path, fixture, mode)
                rows = score_frames(fixture["truth"], predictions, fixture["tap"]["frameIndex"], fixture["size"])
                initial, recoveries = lock_events(rows, fixture["tap"]["frameIndex"])
                sample = {"rows": rows, "initial": initial, "recoveries": recoveries}
                scored.append(sample)
                media = write_review(work, fixture, mode, rows, ffmpeg, Image, ImageDraw, ImageFont)
                expected = fixture["expectedLabel"] or ("person" if fixture["targetKind"] == "person" else None)
                sequences[identifier] = {"scenario": fixture["scenario"], "recognition": detector_recognition(rows, expected), "fixtureSha256": fixture["sha256"],
                                         "predictionSha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                                         "source": fixture["source"], "predictionMetadata": metadata, "metrics": summarize([sample]),
                                         "initialLockEvent": initial, "recoveryEvents": recoveries, "artifacts": media}
            report["modes"][mode] = {"metrics": summarize(scored) if scored else None, "sequences": sequences,
                                     "execution": execution,
                                     "replayDiagnostics": summarize_replay_diagnostics(sequences.values())}
        if baseline is not None:
            old_run = baseline.get("run", {})
            snapshot = source_snapshot(report)
            report["comparison"] = {"baseline": str(baseline_dir.resolve()),
                                    "baselineApkSha256": old_run.get("appSha256"),
                                    "sameBinaries": all(run.get(key) is not None and run[key] == old_run.get(key)
                                                        for key in ("appSha256", "testSha256")),
                                    "sameSourceSnapshot": bool(snapshot and snapshot == source_snapshot(baseline)),
                                    "modes": compare_reports(report, baseline)}
        (work / "summary.json").write_text(pretty_json(report), encoding="utf-8")
        (work / "summary.md").write_text(render_markdown(report), encoding="utf-8")
        write_credits(work, fixtures)
        destination = run_dir / "evaluation"
        former = Path(temp) / "former"
        if destination.exists():
            destination.rename(former)
        try:
            work.rename(destination)
        except OSError:
            if former.exists():
                former.rename(destination)
            raise
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixtures", required=True, type=Path, help="fixture root containing manifest.json")
    parser.add_argument("--run", required=True, type=Path, help="run root containing predictions/<mode>/<sequence>.json")
    parser.add_argument("--compare", type=Path, help="earlier run directory or its archived summary JSON")
    parser.add_argument("--ffmpeg", help="explicit path to a native FFmpeg executable")
    parser.add_argument("--allow-incomplete", action="store_true", help="report marked replay failures separately")
    args = parser.parse_args()
    try:
        evaluate(args.fixtures, args.run, args.compare, args.ffmpeg, args.allow_incomplete)
    except (OSError, KeyError, ValueError) as error:
        parser.exit(1, f"Evaluation failed: {error}\n")
    print(args.run / "evaluation" / "summary.md")


if __name__ == "__main__":
    main()
