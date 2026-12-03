"""Rebuild paired geometry candidate pools from the same JPEG and frozen planning reply."""

import argparse
import base64
from dataclasses import dataclass
import hashlib
import io
import json
import math
from pathlib import Path
import time

from PIL import Image, ImageDraw, ImageFont, ImageOps

from server import composition, qwen
from server.validation import ModelError
from tools.cloud_eval.compare import SAMPLES, write

ROOT = Path(__file__).resolve().parents[2]
TRACES = ROOT / "artifacts/new-cloud-sim/run-final/trace"
STREET_SOURCE = "https://www.loc.gov/pictures/item/2016892308/"
STREET_SHA256 = "91ebcb8c6e8283695ec9ee604ef3ee780d9fd56cde3819c880acd5e2d83b939a"
CASES = ("building", "street", "horizon", "horizon-mirror-1.6x", "horizon-edge", "canopy-texture",
         "still-life", "camera-1x")


@dataclass
class Case:
    name: str
    jpeg: bytes
    body: dict
    planning_reply: dict
    source: dict
    comparison_trace: dict | None = None


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def digest(content):
    return hashlib.sha256(content).hexdigest()


def file_label(path):
    return path.relative_to(ROOT).as_posix()


def archive_case(name, folder):
    path = TRACES / folder / "trace.json"
    trace = read(path)
    body = trace["request_body"].copy()
    entry = body.pop("image_jpeg")
    image_path = path.parent / entry["file"]
    jpeg = image_path.read_bytes()
    if digest(jpeg) != entry["sha256"]:
        raise ValueError(f"Archived reference changed: {image_path}")
    calls = trace["model_calls"]
    return Case(name, jpeg, body, calls[0]["response"],
                {"image": file_label(image_path), "planning": "archived_qwen",
                 "trace": file_label(path), "archived_propose_ms": calls[0]["elapsed_ms"]},
                calls[1] if len(calls) > 1 else None)


def fixed_case(name, filename, subject, description, intent, kind, *, zoom=1, mirror=False):
    path = SAMPLES / filename
    jpeg = path.read_bytes()
    if filename == "street-perspective.jpg":
        if digest(jpeg) != STREET_SHA256:
            raise ValueError("Street sample fingerprint changed")
        credit = {"author": "Harris & Ewing", "sourceUrl": STREET_SOURCE,
                  "license": "Library of Congress, no known publication restrictions",
                  "derivative": "Border crop (54,31,993,765), JPEG recompression"}
    else:
        row = next(row for row in read(SAMPLES / "manifest.json") if row["id"] == path.stem)
        if digest(jpeg) != row["sha256"]:
            raise ValueError(f"Fixture fingerprint changed: {path}")
        credit = {"author": row["author"], "license": row["license"], "sourceUrl": row["source"],
                  "licenseUrl": row["license_url"]}
        credit["manifest"] = file_label(SAMPLES / "manifest.json")

    with Image.open(path) as image:
        width, height = image.size
        if mirror:
            buffer = io.BytesIO()
            ImageOps.mirror(image).save(buffer, "JPEG", quality=94, subsampling=0)
            jpeg = buffer.getvalue()
            subject = [1 - subject[2], subject[1], 1 - subject[0], subject[3]]
            credit["derivative"] = "Horizontal mirror and JPEG recompression for mirror metadata replay"
    anchor = composition.center(subject)
    body = {"subject_id": name, "reference_frame_id": digest(jpeg)[:20], "geometry_version": "geometry-replay-v1",
            "subject_label": description, "subject_box": subject, "anchor": anchor,
            "image_width": width, "image_height": height, "image_orientation": "upright", "mirrored": mirror,
            "photo_aspect": width / height, "reference_zoom": zoom, "zoom_range": [1, 3],
            "selection_source": "region", "selection_scope": "part", "intent": intent}
    # Freeze ordinary proposals before comparing either candidate policy. These are labeled
    # manual and deliberately use typical centered and moderate off-center crop sizes.
    proposals = [{"crop_rect": composition.window(point, side), "shot_type": kind, "required_regions": []}
                 for point, side in (([.5, .52], .79), (anchor, .57))]
    planning = {"decision": "refine", "scene": description, "subject_kind": kind, "head_box": None,
                "subject_context": {"description": description, "scope": "part", "subject_box": subject,
                                    "intent": intent, "required_regions": []}, "proposals": proposals}
    return Case(name, jpeg, body, planning, {"image": file_label(path), "planning": "manual_frozen_fixture",
                                              "photo_credit": credit})


def load_case(name):
    if name == "building":
        return archive_case(name, "0002-composition")
    if name == "canopy-texture":
        return archive_case(name, "0005-composition")
    if name == "camera-1x":
        return archive_case(name, "0003-composition")
    if name == "street":
        return fixed_case(name, "street-perspective.jpg", [.43, .42, .56, .68],
                          "宾夕法尼亚大道中部道路和接近画面中心的有轨电车", "保留沿街纵深和远处街景", "scene")
    if name == "still-life":
        return fixed_case(name, "still_life.jpg", [.33, .25, .72, .58],
                          "白瓷咖啡杯和杯沿", "在保留完整杯口的前提下突出白瓷杯", "object")
    if name in ("horizon", "horizon-mirror-1.6x", "horizon-edge"):
        mirror = name == "horizon-mirror-1.6x"
        if name == "horizon-edge":
            subject = [.002, .79, .12, .89]
        elif mirror:
            subject = [.59, .81, .70, .92]
        else:
            subject = [.58, .80, .72, .92]
        return fixed_case(name, "low_texture.jpg", subject, "蓝色海面上点选的波纹带",
                          "保留海天交界，突出点选海面波纹", "scene", zoom=1.6 if mirror else 1.0,
                          mirror=mirror)
    raise ValueError(f"Unknown case {name}")


def ms(mark):
    return round((time.perf_counter() - mark) * 1000, 2)


def jpeg_bytes(image):
    return base64.b64decode(qwen.jpeg_data_url(image).partition(",")[2])


def build_arm(case, geometry):
    stages = []
    comparison = {}
    body = {**case.body, "image_jpeg": base64.b64encode(case.jpeg).decode("ascii")}
    ref = composition.Reference.read(body)
    start = time.perf_counter()

    def callback(stage, prompt, images):
        stages.append({"name": stage, "since_start_ms": ms(start)})
        if stage == "composition_propose":
            return case.planning_reply
        comparison.update(prompt=prompt, images=images)
        # Keep drives the production endpoint's post-comparison validation. It is omitted
        # from measured choices unless an archived/live model independently returns it.
        return {"decision": "keep", "candidate_id": "c0", "reason": "offline fixture"}

    try:
        result = composition.plan(body, callback, ref=ref, geometry_enabled=geometry)
        total = ms(start)
        if "images" not in comparison:
            comparison["images"] = [("原图，同时是候选 c0", composition.crop_preview(ref.image, composition.FULL))]
            comparison["prompt"] = None
    finally:
        ref.image.close()

    candidates = result["candidates"]
    expected_ids = [candidate["candidate_id"] for candidate in candidates]
    assert len(expected_ids) == len(set(expected_ids)) <= 6 and expected_ids[0] == "c0"
    assert candidates[0]["crop_rect"] == composition.FULL
    assert sum(candidate["source"] == "scene_geometry" for candidate in candidates) <= 1
    cards = []
    for candidate, (label, image) in zip(candidates, comparison.pop("images"), strict=True):
        rect = candidate["crop_rect"]
        l, t, r, b = rect
        width = r - l
        assert 0 <= l < r <= 1 and 0 <= t < b <= 1 and math.isclose(width, b-t, abs_tol=1e-7)
        assert body["reference_zoom"] / width <= body["zoom_range"][1] + 1e-7
        assert l <= body["anchor"][0] <= r and t <= body["anchor"][1] <= b
        if candidate["source"] == "scene_geometry":
            assert composition.covers(rect, body["subject_box"])
        if "pixel_sha256" in candidate:
            assert digest(image.tobytes()) == candidate["pixel_sha256"]
        cards.append({"candidate_id": candidate["candidate_id"], "label": label, "jpeg": jpeg_bytes(image),
                      "image": image})
    proof = {"candidates": candidates, "audit": result["candidate_audit"], "stage_entries": stages,
             "offline_planner_ms": total, "offline_stage_callbacks": len(stages), "actual_model_calls": 0,
             "comparison_prompt_sha256": digest(comparison["prompt"].encode()) if comparison["prompt"] else None,
             "offered_images": [{"candidate_id": card["candidate_id"], "label": card["label"],
                                 "jpeg_sha256": digest(card["jpeg"])} for card in cards]}
    if comparison["prompt"] is None:
        proof["no_compare_result"] = {key: result[key] for key in ("decision", "candidate_id", "reason_code", "target_zoom")}
    archived = case.comparison_trace
    if (archived and comparison["prompt"] == archived["prompt"] and
            [(card["label"], digest(card["jpeg"])) for card in cards] ==
            [(row["label"], row["sha256"]) for row in archived["images"]]):
        proof["exact_archive_comparison"] = {"response": archived["response"], "elapsed_ms": archived["elapsed_ms"]}
    return proof, {"prompt": comparison["prompt"], "cards": cards}


def live_compare(client, proof, offered, reverse):
    cards = offered["cards"][::-1] if reverse else offered["cards"]
    evidence = {"position": "reversed" if reverse else "forward",
                "candidate_ids_in_order": [card["candidate_id"] for card in cards],
                "candidate_jpeg_sha256": [digest(card["jpeg"]) for card in cards]}
    start = time.perf_counter()
    proof["actual_model_calls"] += 1
    try:
        with qwen.request_deadline(time.monotonic() + 45):
            response = client.complete(offered["prompt"], [(card["label"], card["image"]) for card in cards])
        evidence["raw_reply"] = response
        decision, picked, reason = composition._comparison_choice(response, proof["candidates"])
        evidence.update(decision=decision, selected_id=picked, reason=reason)
    except ModelError as exc:
        evidence.update(error=str(exc), reason_code=exc.reason_code)
    evidence["elapsed_ms"] = ms(start)
    proof.setdefault("live_comparisons", []).append(evidence)


def selected_id(proof):
    if proof.get("live_comparisons"):
        return proof["live_comparisons"][0].get("selected_id")
    if proof.get("exact_archive_comparison"):
        return proof["exact_archive_comparison"]["response"].get("candidate_id")
    return proof.get("no_compare_result", {}).get("candidate_id")


def render_sheet(case, baseline, enhanced, baseline_images, enhanced_images, path):
    cell_w, cell_h = 194, 214
    bg, muted, ink, geometry_color = "#101b28", "#a6b9ce", "#edf5fa", "#70f1be"
    result = Image.new("RGB", (6 * cell_w + 30, 672), bg)
    draw = ImageDraw.Draw(result)
    title = ImageFont.load_default(size=22)
    font = ImageFont.load_default(size=14)
    draw.text((16, 9), f"{case.name}  |  zoom {case.body['reference_zoom']}x  |  fixed reference / fixed proposals",
              fill=ink, font=title)
    draw.text((16, 38), "Green outline = candidate from scene evidence; yellow label = historical/live choice or original-only.",
              fill=muted, font=font)
    for row, label, proof, offer in ((0, "BASELINE", baseline, baseline_images),
                                     (1, "GEOMETRY ON", enhanced, enhanced_images)):
        y = 66 + 295 * row
        pick = selected_id(proof)
        draw.text((16, y), label, fill=ink, font=title)
        tag = "live choice" if proof.get("live_comparisons") else "exact archived choice" if proof.get("exact_archive_comparison") else "original only" if proof.get("no_compare_result") else "choice not measured"
        draw.text((16, y+28), f"{tag}: {pick or '-'}", fill=muted, font=font)
        for index, (candidate, card) in enumerate(zip(proof["candidates"], offer["cards"], strict=True)):
            x, top = 16 + cell_w * index, y + 54
            rect = candidate["crop_rect"]
            z = case.body["reference_zoom"] / (rect[2] - rect[0])
            # Use the actual JPEG representation sent to the provider, not another crop.
            with Image.open(io.BytesIO(card["jpeg"])) as photographed:
                preview = ImageOps.contain(photographed, (cell_w-12, cell_h-20))
                result.paste(preview, (x + (cell_w-12-preview.width)//2, top + (cell_h-20-preview.height)//2))
            is_geometry = candidate["source"] == "scene_geometry"
            if is_geometry:
                draw.rectangle((x-1, top-1, x+cell_w-12, top+cell_h-20), outline=geometry_color, width=2)
            color = "#fcce6d" if pick == candidate["candidate_id"] else geometry_color if is_geometry else ink
            draw.text((x, top+cell_h-12), f"{candidate['candidate_id']}  {candidate['source']}  {z:.2f}x", fill=color, font=font)
    result.save(path, "JPEG", quality=91, subsampling=0)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--case", choices=CASES, action="append")
    parser.add_argument("--live", action="store_true", help="Send both changed arms to the existing Qwen provider")
    parser.add_argument("--reverse-case", choices=CASES, action="append", default=[],
                        help="Repeat changed arms with only image sequence reversed")
    parser.add_argument("--max-live-calls", type=int, default=0)
    args = parser.parse_args()
    if args.output.exists() and any(args.output.iterdir()):
        parser.error("Use an empty output directory to keep run records distinct")
    if args.live and args.max_live_calls < 2:
        parser.error("--live requires an explicit --max-live-calls of at least 2")
    args.output.mkdir(parents=True, exist_ok=True)
    client = qwen.QwenClient() if args.live else None
    attempted = 0
    summary = []
    cases = args.case or CASES
    for name in dict.fromkeys(cases):
        case = load_case(name)
        baseline, baseline_images = build_arm(case, False)
        enhanced, enhanced_images = build_arm(case, True)
        left = {card["candidate_id"]: card["jpeg_sha256"] for card in baseline["offered_images"]}
        right = {card["candidate_id"]: card["jpeg_sha256"] for card in enhanced["offered_images"]}
        changed = left != right
        geometry = [item for item in enhanced["audit"] if item["source"] == "scene_geometry"]
        shared = {key: value for key, value in left.items() if key in right and right[key] == value}
        assert "c0" in shared and len(left.keys() - shared.keys()) <= 1 and len(right.keys() - shared.keys()) <= 1
        goal = 4 if name in args.reverse_case else 2
        if client and changed and attempted + goal <= args.max_live_calls:
            for reverse in (False, True) if name in args.reverse_case else (False,):
                for proof, offered in ((baseline, baseline_images), (enhanced, enhanced_images)):
                    live_compare(client, proof, offered, reverse)
                    attempted += 1
        for proof in (baseline, enhanced):
            for entry in proof.get("live_comparisons", []):
                if entry["position"] == "reversed":
                    assert entry["candidate_jpeg_sha256"] == proof["live_comparisons"][0]["candidate_jpeg_sha256"][::-1]
        report = {"case": name, "reference_sha256": digest(case.jpeg), "input": case.body, "source": case.source,
                  "frozen_planning_reply": case.planning_reply, "pool_changed": changed,
                  "shared_candidate_jpeg_sha256": shared, "geometry": geometry,
                  "baseline": baseline, "geometry_enabled": enhanced}
        write(args.output / f"{name}.json", report)
        render_sheet(case, baseline, enhanced, baseline_images, enhanced_images, args.output / f"{name}.jpg")
        summary.append({"case": name, "pool_changed": changed, "candidate_count": [len(left), len(right)],
                        "geometry": geometry, "baseline_choice": selected_id(baseline),
                        "geometry_enabled_choice": selected_id(enhanced),
                        "actual_model_calls": baseline["actual_model_calls"] + enhanced["actual_model_calls"],
                        "traces": f"{name}.json", "contact_sheet": f"{name}.jpg"})
        print(name, "changed" if changed else "identical", len(left), len(right),
              [(item.get("status"), item.get("reason")) for item in geometry],
              selected_id(baseline), selected_id(enhanced), flush=True)
    write(args.output / "summary.json", {"method": "same reference and fixed first-stage reply; isolated planner runs; service cache bypassed",
                                        "model": qwen.MODEL_NAME if client else None, "actual_model_calls": attempted,
                                        "cases": summary})


if __name__ == "__main__":
    main()
