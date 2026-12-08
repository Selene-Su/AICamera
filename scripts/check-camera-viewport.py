"""Check static-scene preview/JPEG pairs from testPhotoRatiosMatchLiveFinderAndSavedJpeg.

Usage: python scripts/check-camera-viewport.py artifacts/camera-layout/runtime
Requires Pillow, NumPy and OpenCV (SIFT). Outputs JSON; fails on missing or displaced imagery.
"""
import argparse
import json
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageOps


def grid_matches(preview, jpeg):
    """Independent landmarks in a fixed grid, including corners and edges with few SIFT keypoints."""
    height, width = preview.shape
    half = max(8, round(min(width, height) * .035))
    search = max(8, round(min(width, height) * .10))
    source, destination = [], []
    for y in np.linspace(half + 1, height - half - 1, 9, dtype=int):
        for x in np.linspace(half + 1, width - half - 1, 7, dtype=int):
            patch = preview[y-half:y+half+1, x-half:x+half+1]
            if patch.std() < 8:
                continue
            left, top = max(0, x-half-search), max(0, y-half-search)
            region = jpeg[top:y+half+search+1, left:x+half+search+1]
            scores = cv2.matchTemplate(region, patch, cv2.TM_CCOEFF_NORMED)
            _, best, _, (bx, by) = cv2.minMaxLoc(scores)
            if best < .90:
                continue
            exclusion = max(3, half // 4)
            scores[max(0, by-exclusion):by+exclusion+1, max(0, bx-exclusion):bx+exclusion+1] = -1
            if best - scores.max() >= .05:  # Ignore ambiguous repeats, e.g. tiled floors or a checkerboard.
                source.append((x, y))
                destination.append((left + bx + half, top + by + half))
    return np.float32(source).reshape(-1, 2), np.float32(destination).reshape(-1, 2)


def measure(source, destination, size, native_size, minimum):
    if len(source) < minimum:
        return dict(matches=len(source), passed=False, reason="insufficient unique correspondences")
    transform, mask = cv2.estimateAffine2D(source, destination, method=cv2.RANSAC, ransacReprojThreshold=2)
    if transform is None:
        return dict(matches=len(source), passed=False, reason="no consistent geometry")
    count = len(source)
    inliers = mask.ravel() != 0
    source, destination = source[inliers], destination[inliers]
    coverage = cv2.contourArea(cv2.convexHull(source)) / (size[0] * size[1])
    # Displacement against the identity mapping, not the much smaller fitted-model residual.
    pixel_scale = np.array(native_size) / size
    p95 = float(np.percentile(np.linalg.norm((destination - source) * pixel_scale, axis=1), 95))
    probes = np.float32([[.05, .05], [.95, .05], [.5, .5], [.05, .95], [.95, .95]]) * size
    mapped = probes @ transform[:, :2].T + transform[:, 2]
    offsets = np.linalg.norm((mapped - probes) * pixel_scale, axis=1)
    limit = min(native_size) * .02
    distance_ok = p95 <= limit and offsets.max() <= limit
    return dict(matches=count, inliers=len(source), coverage=round(coverage, 3),
                p95FeatureErrorPx=round(p95, 2), limitPx=round(limit, 2),
                predictedErrorPx=dict(zip(("topLeft", "topRight", "center", "bottomLeft", "bottomRight"),
                                          offsets.round(2).tolist())),
                onlyCoverageFailed=bool(len(source) >= minimum and distance_ok and coverage < .20),
                passed=bool(len(source) >= minimum and coverage >= .20 and distance_ok))


def upright_pixels(path):
    with Image.open(path) as image:
        return np.asarray(ImageOps.exif_transpose(image).convert("L"))


def centered_crop(full, width, height):
    """Expected field of view of the selected aspect within the same full 4:3 shot."""
    source_height, source_width = full.shape
    crop_width = min(source_width, round(source_height * width / height))
    crop_height = min(source_height, round(source_width * height / width))
    x, y = (source_width - crop_width) // 2, (source_height - crop_height) // 2
    return full[y:y + crop_height, x:x + crop_width]


def compare(preview, jpeg):
    height, width = preview.shape
    saved_height, saved_width = jpeg.shape
    result = {"preview": [width, height], "jpegUpright": [saved_width, saved_height]}
    if abs(width / height - saved_width / saved_height) > .004:
        return dict(result, passed=False, reason="aspect mismatch")

    # Compare both images in the same upright coordinate system, independently of their resolutions.
    # Preserve fine texture on device previews (a downsampled checkerboard creates false matches).
    scale = min(1, 1280 / max(width, height))
    size = (round(width * scale), round(height * scale))
    sift = cv2.SIFT_create(nfeatures=1600)
    keypoints, descriptors = [], []
    images = [cv2.resize(frame, size, interpolation=cv2.INTER_AREA) for frame in (preview, jpeg)]
    for gray in images:
        points, desc = sift.detectAndCompute(gray, None)
        if desc is None or len(desc) < 2:
            return dict(result, passed=False, reason="insufficient texture")
        keypoints.append(points)
        descriptors.append(desc)
    # Keep unambiguous matches; repeated tiles and compression artifacts can otherwise dominate.
    candidates = cv2.BFMatcher().knnMatch(*descriptors, k=2)
    matches = [a for a, b in candidates if a.distance < .75 * b.distance]
    if len(matches) < 12:
        return dict(result, passed=False, matches=len(matches), reason="insufficient feature matches")
    source = np.float32([keypoints[0][m.queryIdx].pt for m in matches])
    destination = np.float32([keypoints[1][m.trainIdx].pt for m in matches])
    sift_result = measure(source, destination, size, (width, height), 12)
    result.update(sift_result)
    if sift_result.get("onlyCoverageFailed"):
        # Keep the original SIFT verdict. Independently estimate an affine map from grid patches
        # when sparse landmarks fail to span the scene; no SIFT model is used to select these.
        def grid_check(photo):
            return measure(*grid_matches(images[0], photo), size, (width, height), 6)
        result["independentGrid"] = grid_check(images[1])
        shift = round(.06 * min(size))
        moved = cv2.warpAffine(images[1], np.float32([[1, 0, shift], [0, 1, 0]]), size)
        result["gridNegativeControl"] = dict(shiftPreviewPixels=round(shift * width / size[0], 2), **grid_check(moved))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    checks = []
    for manifest in sorted(args.directory.rglob("metrics.json")):
        rows = json.loads(manifest.read_text(encoding="utf-8"))
        labels = [row["ratio"] for row in rows]
        if sorted(labels) != ["1:1", "3:4", "9:16"]:
            raise ValueError(f"Incomplete capture set: {manifest}: {labels}")
        full = upright_pixels(manifest.with_name("3-4-original.jpg"))
        for label in labels:
            stem = label.replace(":", "-")
            screen = manifest.parent.relative_to(args.directory).as_posix()
            saved = upright_pixels(manifest.with_name(stem + "-original.jpg"))
            result = compare(upright_pixels(manifest.with_name(stem + "-preview.png")), saved)
            checks.append(dict(screen=screen, ratio=label, comparison="preview-to-photo", **result))
            if label != "3:4":
                height, width = saved.shape
                crop = centered_crop(full, width, height)
                result = compare(crop, saved)
                checks.append(dict(screen=screen, ratio=label, comparison="center-of-full-photo", **result))
    print(json.dumps(checks, indent=2))
    def verified(row):
        if row["passed"] or not row.get("onlyCoverageFailed"):
            return row["passed"]
        control = row["gridNegativeControl"]
        return (row["independentGrid"]["passed"] and not control["passed"]
                and control.get("p95FeatureErrorPx", 0) > row["limitPx"])
    return 0 if checks and all(verified(row) for row in checks) else 1


if __name__ == "__main__":
    raise SystemExit(main())
