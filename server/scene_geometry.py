"""Find one conservative same-aspect composition based on a visible horizontal boundary."""

from math import atan2, degrees
from statistics import median

from PIL import Image, ImageOps

GEOMETRY_TYPE = "horizontal_structure"
SUBJECT_MARGIN = .04
_GRID_LIMIT = 192
_PROBES = 48


def _horizontal_boundary(image):
    with ImageOps.grayscale(image) as gray:
        gray.thumbnail((_GRID_LIMIT, _GRID_LIMIT), Image.Resampling.LANCZOS)
        width, height = gray.size
        if min(width, height) < 48:
            return None, {"reason": "INSUFFICIENT_ANALYSIS_PIXELS"}
        pixels = gray.load()

        # Sample across the image, avoiding the resampling halo at the very edge.
        columns = [round((width - 1) * (.035 + .93 * i / (_PROBES - 1))) for i in range(_PROBES)]
        half_step = max(1, round(height * .009))
        shoulder = 3 * half_step
        y_start = round((height - 1) * .18)
        y_stop = round((height - 1) * .82)
        responses = {
            y: [pixels[x, y + half_step] - pixels[x, y - half_step] for x in columns]
            for y in range(y_start - shoulder, y_stop + shoulder + 1)
        }

    texture = sorted(abs(value) for row in responses.values() for value in row)
    threshold = max(9.0, 1.25 * texture[int(.82 * len(texture))])
    slopes = range(-shoulder, shoulder + 1, half_step)
    tested = []
    for y in range(y_start, y_stop + 1):
        for rise in slopes:
            # Search only slight tilt. The resulting crop itself remains axis-aligned.
            angle = abs(degrees(atan2(rise, columns[-1] - columns[0])))
            if angle > 2.5:
                continue
            line = [responses[y + round(rise * (i / (_PROBES - 1) - .5))][i]
                    for i in range(_PROBES)]
            sign = 1 if sum(line) >= 0 else -1
            support = [i for i, value in enumerate(line) if value * sign >= threshold]
            if not support:
                continue
            coverage = len(support) / _PROBES
            strength = median(line[i] * sign for i in support)
            tested.append((coverage * strength, coverage, strength, y, rise, support))

    if not tested:
        return None, {"reason": "NO_COHERENT_HORIZONTAL_BOUNDARY",
                      "evidence": {"contrast_threshold": round(threshold, 2)}}

    def spans_frame(hit):
        # Disjoint strong edges in only one part of the frame are insufficient.
        return hit[1] >= .73 and all(sum(start <= column < start + 8 for column in hit[5]) >= 3
                                     for start in range(0, _PROBES, 8))

    coherent = [hit for hit in tested if spans_frame(hit)]
    best = max(coherent or tested, key=lambda row: (row[0], row[1], -abs(row[4]), -row[3]))
    score, coverage, strength, y, rise, _ = best
    evidence = {"line_y": round(y / (height - 1), 4),
                "line_angle_deg": round(degrees(atan2(rise, columns[-1] - columns[0])), 2),
                "column_coverage": round(coverage, 3), "median_luma_step": round(strength, 2),
                "contrast_threshold": round(threshold, 2)}
    if not coherent:
        return None, {"reason": "NO_COHERENT_HORIZONTAL_BOUNDARY", "evidence": evidence}
    # Repeated independent stripes are not a reliable scene boundary.
    if any(abs(other[3] - y) > 2 * shoulder and other[0] >= .87 * score for other in coherent):
        return None, {"reason": "AMBIGUOUS_HORIZONTAL_BOUNDARY", "evidence": evidence}
    confidence = coverage * min(1.0, strength / (2 * threshold))
    return y / (height - 1), {"confidence": round(confidence, 3), "evidence": evidence}


def _place_crop(line, subject, bounds, minimum_side):
    target_third = 1 / 3 if line < .5 else 2 / 3
    if abs(line - target_third) < .035:
        return None, "BOUNDARY_ALREADY_WELL_PLACED"

    subject_span = max(subject[2] - subject[0], subject[3] - subject[1])
    lower = max(.70, minimum_side, bounds[2] - bounds[0], bounds[3] - bounds[1],
                subject_span / (1 - 2 * SUBJECT_MARGIN))
    if lower >= .94:
        return None, "NO_CROP_SLACK"
    source_margin = min(subject[0], subject[1], 1 - subject[2], 1 - subject[3])
    if source_margin + 1e-7 < lower * SUBJECT_MARGIN:
        return None, "SUBJECT_AT_FRAME_EDGE"

    cx = (subject[0] + subject[2]) / 2
    # Retain the widest framing that meaningfully moves the boundary toward a third.
    for side in sorted({.92, .86, .80, .74, lower}, reverse=True):
        margin = side * SUBJECT_MARGIN
        if side < lower or source_margin + 1e-7 < margin:
            continue
        # Pad the selected subject while keeping any protected region in source coordinates.
        l, t = [max(0, min(bounds[i], subject[i] - margin)) for i in (0, 1)]
        r, b = [min(1, max(bounds[i], subject[i] + margin)) for i in (2, 3)]
        if max(r - l, b - t) > side + 1e-7:
            continue
        left = min(1 - side, l, max(0, r - side, cx - side / 2))
        top = min(1 - side, t, max(0, b - side, line - target_third * side))
        placed = (line - top) / side
        if abs(line - target_third) - abs(placed - target_third) >= .028:
            return [left, top, left + side, top + side], "HORIZONTAL_BOUNDARY_PLACEMENT"
    return None, "NO_FEASIBLE_BOUNDARY_IMPROVEMENT"


def propose(image, subject, protected_bounds, minimum_side):
    """Return a normalized square crop and diagnostics for the existing legal-candidate pool."""
    info = {"geometry_type": GEOMETRY_TYPE}
    if minimum_side >= .94:
        return None, {**info, "reason": "NO_CROP_SLACK"}

    line, evidence = _horizontal_boundary(image)
    info.update(evidence)
    if line is None:
        return None, info

    rect, reason = _place_crop(line, subject, protected_bounds, minimum_side)
    info["reason"] = reason
    if rect is not None:
        info["evidence"]["line_y_in_crop"] = round((line - rect[1]) / (rect[3] - rect[1]), 4)
    return rect, info
