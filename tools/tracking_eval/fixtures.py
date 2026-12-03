#!/usr/bin/env python3
"""Render deterministic replay fixtures from licensed, manually annotated photographs."""

import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import tempfile

import cv2
import numpy as np


DATASET = Path(__file__).resolve().parent / "dataset" / "manifest.json"


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def intersect(a, b):
    if a is None or b is None:
        return None
    x1, y1 = max(a[0], b[0]), max(a[1], b[1])
    x2, y2 = min(a[0] + a[2], b[0] + b[2]), min(a[1] + a[3], b[1] + b[3])
    return (x1, y1, x2 - x1, y2 - y1) if x2 > x1 and y2 > y1 else None


def area(box):
    return box[2] * box[3] if box is not None else 0.0


def project(box, window):
    x, y, width, height = window
    return ((box[0] - x) / width, (box[1] - y) / height, box[2] / width, box[3] / height)


def interpolate(keyframes, frame, camera_bezier=None):
    for (start, *left), (end, *right) in zip(keyframes, keyframes[1:]):
        if frame <= end:
            progress = (frame - start) / (end - start)
            eased = progress * progress * (3 - 2 * progress)
            values = [a + (b - a) * eased for a, b in zip(left, right)]
            if camera_bezier and str(start) in camera_bezier:
                first, second = camera_bezier[str(start)]
                t, u = eased, 1 - eased
                values[:2] = [
                    u**3 * a + 3 * u**2 * t * b + 3 * u * t**2 * c + t**3 * d
                    for a, b, c, d in zip(left[:2], first, second, right[:2])
                ]
            return values
    return keyframes[-1][1:]


def viewport(scene, frame, source_size, output_size):
    source_width, source_height = source_size
    output_width, output_height = output_size
    cx, cy, height = interpolate(scene["camera"], frame, scene.get("cameraBezier"))
    if "jitter" in scene:
        amplitude_x, amplitude_y, start = scene["jitter"]
        if frame >= start:
            t = frame - start
            gain = min(t / 4, 1)
            cx += gain * amplitude_x * math.sin(t * 1.73)
            cy += gain * amplitude_y * math.sin(t * 2.11)
    width = height * source_height / source_width * output_width / output_height
    x, y = cx - width / 2, cy - height / 2
    if min(x, y) < 0 or max(x + width, y + height) > 1:
        # Interpolation at a touching edge can leave the image by a floating-point ulp.
        if min(x, y) < -1e-12 or max(x + width, y + height) > 1 + 1e-12:
            raise ValueError(f"{scene['id']} frame {frame}: crop leaves the source photo")
        width, height = min(1., width), min(1., height)
        x = max(0., min(x, 1. - width))
        y = max(0., min(y, 1. - height))
    return (x, y, width, height)


def vector(value, size):
    return (isinstance(value, list) and len(value) == size
            and all(type(n) in (int, float) and math.isfinite(n) for n in value))


def validate_keyframes(scene, name, size):
    frames = scene[name]
    if not isinstance(frames, list) or not frames:
        raise ValueError(f"{scene['id']}: {name} needs at least one keyframe")
    previous = -1
    for row in frames:
        if (not vector(row, size) or type(row[0]) is not int or not previous < row[0] < scene["frameCount"]
                or (previous == -1 and row[0] != 0)):
            raise ValueError(f"{scene['id']}: {name} needs increasing frame indices starting at 0")
        previous = row[0]


def validate_dataset(config):
    if not isinstance(config, dict) or config.get("schemaVersion") != 1:
        raise ValueError("Expected dataset schemaVersion 1")
    size, fps = config.get("frameSize"), config.get("fps")
    if not vector(size, 2) or not all(type(n) is int and n > 0 for n in size):
        raise ValueError("frameSize needs two positive integers")
    if type(fps) not in (int, float) or not 1 <= fps <= 240:
        raise ValueError("Android replay requires fps between 1 and 240")
    if not isinstance(config.get("scenes"), list) or not config["scenes"]:
        raise ValueError("Dataset needs at least one scene")
    ids = set()
    for scene in config["scenes"]:
        seq = scene["id"]
        if not isinstance(seq, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*", seq) or seq in ids:
            raise ValueError(f"Invalid or duplicate sequence ID: {seq}")
        ids.add(seq)
        if type(scene["frameCount"]) is not int or scene["frameCount"] < 1:
            raise ValueError(f"{seq}: frameCount must be a positive integer")
        if type(scene["tapFrame"]) is not int or scene["tapFrame"] != 0 or not vector(scene["tap"], 2):
            raise ValueError(f"{seq}: device replay needs one tap on frame 0")
        boxes = [scene["target"], *scene.get("distractors", [])]
        for box in boxes:
            if (not vector(box, 4) or min(box[:2]) < 0 or min(box[2:]) <= 0
                    or box[0] + box[2] > 1 or box[1] + box[3] > 1):
                raise ValueError(f"{seq}: target and distractor boxes must be inside the source photo")
        validate_keyframes(scene, "camera", 4)
        if any(not 0 < row[3] <= 1 for row in scene["camera"]):
            raise ValueError(f"{seq}: camera height must be in (0, 1]")
        starts = {str(row[0]) for row in scene["camera"][:-1]}
        curves = scene.get("cameraBezier", {})
        if not isinstance(curves, dict) or not curves.keys() <= starts:
            raise ValueError(f"{seq}: cameraBezier keys must identify the start of a camera segment")
        for points in curves.values():
            if (not isinstance(points, list) or len(points) != 2
                    or not all(vector(p, 2) and min(p) >= 0 and max(p) <= 1 for p in points)):
                raise ValueError(f"{seq}: cameraBezier needs two normalized [x, y] control points per segment")
        if "jitter" in scene:
            j = scene["jitter"]
            if not vector(j, 3) or min(j) < 0 or type(j[2]) is not int or j[2] >= scene["frameCount"]:
                raise ValueError(f"{seq}: jitter needs x/y amplitudes and a start frame")
        if "occluder" in scene:
            validate_keyframes(scene, "occluder", 5)
            if any(min(row[3:]) <= 0 for row in scene["occluder"]):
                raise ValueError(f"{seq}: occluder width and height must be positive")


def render_view(image, window, output_size):
    x, y, width, height = window
    source_height, source_width = image.shape[:2]
    output_width, output_height = output_size
    sx = width * source_width / output_width
    sy = height * source_height / output_height
    # Normalized boxes use pixel edges. OpenCV indexes pixel centers.
    inverse = np.array(((sx, 0, x * source_width + (sx - 1) / 2),
                        (0, sy, y * source_height + (sy - 1) / 2)))
    return cv2.warpAffine(image, inverse, output_size, flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP,
                          borderMode=cv2.BORDER_REPLICATE)


def draw_occluder(frame, keys, index, scale):
    x, y, width, height = interpolate(keys, index)
    frame_height, frame_width = frame.shape[:2]
    # Snap on the standard raster so both profiles use the same normalized rectangle.
    frame_width //= scale
    frame_height //= scale
    left, right = round(x * frame_width), round((x + width) * frame_width)
    top, bottom = round(y * frame_height), round((y + height) * frame_height)
    left, right = max(0, left), min(frame_width, right)
    top, bottom = max(0, top), min(frame_height, bottom)
    if left >= right or top >= bottom:
        return None
    # The moving rectangular card is a controlled occlusion overlay, not a generated photo.
    frame[top * scale:bottom * scale, left * scale:right * scale] = (43, 41, 39)
    return (left / frame_width, top / frame_height, (right - left) / frame_width, (bottom - top) / frame_height)


def normalize_box(box):
    return [round(value, 8) for value in box] if box is not None else None


def checksummed_photo(directory, photo):
    path = directory / photo["file"]
    with path.open("rb") as source:
        digest = hashlib.sha256()
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    if digest.hexdigest() != photo["sha256"]:
        raise ValueError(f"Source photo checksum mismatch: {path}")
    image = cv2.imread(str(path), cv2.IMREAD_COLOR)
    if image is None or [image.shape[1], image.shape[0]] != photo["dimensions"]:
        raise ValueError(f"Source photo dimensions mismatch: {path}")
    height, width = image.shape[:2]
    scale = min(1.0, 2048 / max(width, height))
    if scale < 1:
        # Prefilter very large sources to reduce detail flicker during subpixel camera motion.
        image = cv2.resize(image, (round(width * scale), round(height * scale)), interpolation=cv2.INTER_AREA)
    return image


def render_sequence(destination, config, scene, image, scale, overview=False):
    sequence = destination / scene["id"]
    input_dir = sequence / "input"
    frames_dir = input_dir / "frames"
    frames_dir.mkdir(parents=True, exist_ok=True)
    width, height = config["frameSize"]
    output_size = (width * scale, height * scale)
    fps = config["fps"]
    source_height, source_width = image.shape[:2]
    screen = (0.0, 0.0, 1.0, 1.0)
    inputs, truth, windows = [], [], []
    tap_frame = scene["tapFrame"]
    tap = None
    for index in range(scene["frameCount"]):
        window = viewport(scene, index, (source_width, source_height), (width, height))
        if overview:
            windows.append(window)
        pixels = render_view(image, window, output_size)
        occluder = draw_occluder(pixels, scene["occluder"], index, scale) if "occluder" in scene else None
        complete_box = project(scene["target"], window)
        target = intersect(complete_box, screen)
        covered = area(intersect(target, occluder)) / area(target) if target else 0.0
        distractors = [intersect(project(box, window), screen) for box in scene.get("distractors", [])]
        timestamp = round(index * 1000 / fps)
        relpath = f"frames/{index:04}.jpg"
        if not cv2.imwrite(str(input_dir / relpath), pixels, [cv2.IMWRITE_JPEG_QUALITY, 90]):
            raise OSError(f"Could not write {input_dir / relpath}")
        visible = target is not None and covered < 1 - 1e-8
        inputs.append({"path": relpath, "timestampMs": timestamp})
        truth.append({
            "frameIndex": index,
            "timestampMs": timestamp,
            "bbox": normalize_box(target),
            "visible": visible,
            "inFrameFraction": round(area(target) / area(complete_box), 8),
            "occlusionFraction": round(covered, 8),
            "distractorBoxes": [normalize_box(box) for box in distractors if box is not None],
        })
        if index == tap_frame:
            tx, ty = scene["tap"]
            tap_x = (tx - window[0]) / window[2]
            tap_y = (ty - window[1]) / window[3]
            covered_tap = (occluder and occluder[0] <= tap_x < occluder[0] + occluder[2]
                           and occluder[1] <= tap_y < occluder[1] + occluder[3])
            if covered_tap or not visible or not (target[0] <= tap_x <= target[0] + target[2]
                                                  and target[1] <= tap_y <= target[1] + target[3]):
                raise ValueError(f"{scene['id']}: tap is outside the visible target")
            tap = {"frameIndex": index, "x": round(tap_x, 8), "y": round(tap_y, 8)}
    if tap is None:
        raise ValueError(f"{scene['id']}: tap frame is unavailable")
    write_json(input_dir / "manifest.json", {"sequenceId": scene["id"], "fps": fps, "frames": inputs, "tap": tap})
    annotations = {"schemaVersion": 1, "sequenceId": scene["id"], "fps": fps,
                   "scenario": scene["scenario"], "targetKind": scene["targetKind"], "frames": truth}
    if "expectedLabel" in scene:
        annotations["expectedLabel"] = scene["expectedLabel"]
    write_json(sequence / "truth.json", annotations)
    if overview:
        if __package__:
            from .overview import write_overview
        else:
            from overview import write_overview
        write_overview(sequence, image, scene, windows, inputs, truth, tap)


def generate(destination, dataset, config, profile, overview):
    scale = 2 if profile == "camera" else 1
    sequences = []
    for scene in config["scenes"]:
        photo = scene["photo"]
        image = checksummed_photo(dataset.parent, photo)
        render_sequence(destination, config, scene, image, scale, overview)
        sequences.append({"id": scene["id"], "scenario": scene["scenario"], "frameCount": scene["frameCount"],
                          "targetKind": scene["targetKind"], "source": photo})
        print(f"{scene['id']}: {scene['frameCount']} frames")
    manifest = {"schemaVersion": 1, "fps": config["fps"],
                "frameSize": [dimension * scale for dimension in config["frameSize"]], "sequences": sequences}
    if profile == "camera":
        manifest["profile"] = profile
    write_json(destination / "manifest.json", manifest)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path, help="Output directory for JPEG frames and labels")
    parser.add_argument("--profile", choices=("standard", "camera"), default="standard",
                        help="standard: dataset frame size (default 480x640), camera: double its dimensions")
    parser.add_argument("--dataset", type=Path, help="Scene JSON; relative photo paths resolve from this file")
    parser.add_argument("--overview", action="store_true", help="Also write a host-only viewport diagram and trajectory")
    args = parser.parse_args()
    dataset = args.dataset or DATASET
    cv2.setNumThreads(1)
    try:
        config = json.loads(dataset.read_text(encoding="utf-8"))
        validate_dataset(config)
        if args.dataset or args.overview:
            output = args.output.resolve()
            if output.exists() and (not output.is_dir() or any(output.iterdir())):
                parser.error("--dataset/--overview requires a new or empty --output directory")
            output.parent.mkdir(parents=True, exist_ok=True)
            with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
                stage = Path(tmp) / "fixtures"
                generate(stage, dataset, config, args.profile, args.overview)
                stage.replace(output)
        else:
            args.output.mkdir(parents=True, exist_ok=True)
            index = args.output / "manifest.json"
            if index.is_file():
                previous = json.loads(index.read_text(encoding="utf-8"))
                if [s["id"] for s in previous["sequences"]] != [s["id"] for s in config["scenes"]]:
                    parser.error("--output already contains a different dataset")
            generate(args.output, dataset, config, args.profile, args.overview)
    except (KeyError, TypeError, ValueError, OSError) as err:
        parser.error(str(err))


if __name__ == "__main__":
    main()
