"""Compare one direct provider call with the actual two-call HTTP planner on fixed photographs."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import math
from pathlib import Path
import time
from urllib import error, request
import uuid

from PIL import Image, ImageDraw, ImageOps
from server.qwen import QwenClient

SAMPLES = Path(__file__).parent / "samples"
LEGACY_CAPABILITIES = {
    "renderer_version": "cpu-lut-v1",
    "filters": [
        {"filter_id": name, "strength_min": .01, "strength_max": 1, "strength_step": .01}
        for name in ("POSITIVE_FILM", "NEGATIVE_FILM", "VIVID_LANDSCAPE", "MUTED_NATURAL", "MONO",
                     "SOFT_PORTRAIT", "SOFT_FILM", "CLEAR", "WARM_LIGHT")
    ],
}
RENDER_CAPABILITIES = {
    "renderer_version": "android-srgb-matrix-v2",
    "recipe_version": 2,
    "filters": [
        {"filter_id": name, "strength_min": .001, "strength_max": 1, "strength_step": .001}
        for name in ("CLEAR", "WARM_LIGHT", "SOFT_PORTRAIT", "SOFT_FILM", "VIVID_LANDSCAPE", "MONO")
    ],
}
DIRECT = """你是相机取景师。本次只看这张完整照片，依据选定对象、主体表达和背景关系决定最佳取景。
只返回 JSON 对象，包含 decision (keep/refine/need_reframe), crop_rect, reason (简短中文)。
crop_rect 是归一化 [left,top,right,bottom]，在 0 到 1 之间。保持原照片画幅，框的归一化宽和高相等。
keep 对应 [0,0,1,1]，need_reframe 对应 null。人像注意头部和构图类型，尊重边缘和必要内容。
原倍率 1，可达 1 至 3 倍。取景框不等于主体框。固定的主体及锚点如下。"""


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n")


def issue(endpoint, body):
    req = request.Request(endpoint, json.dumps(body).encode(), {"Content-Type": "application/json"})
    try:
        with request.urlopen(req, timeout=185) as response:
            return json.load(response)
    except error.HTTPError as exc:
        return {"http_status": exc.code, **json.loads(exc.read())}


def run_case(row, output, backend, mode):
    path = SAMPLES / (row["id"] + ".jpg")
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != row["sha256"]:
        raise ValueError(f"Changed sample {path}")
    subject = {key: row[key] for key in ("subject_label", "subject_box", "anchor")}
    for method in ("direct", "plan"):
        if mode not in ("both", method):
            continue
        dest = output / method / (row["id"] + ".json")
        if dest.exists():  # Interrupted runs resume without paying for completed calls.
            continue
        start = time.monotonic()
        try:
            if method == "direct":
                with Image.open(path) as frame:
                    reply = QwenClient().complete(DIRECT + json.dumps(subject, ensure_ascii=False), [("完整原图", frame)])
                reply["metrics"] = {"calls": 1, "elapsed_ms": round(1000 * (time.monotonic() - start))}
            else:
                width, height = row["size"]
                whole_object = row.get("legacy_label") in ("person", "animal")
                body = dict(subject, subject_id=row["id"], reference_frame_id=row["sha256"][:20],
                            session_id=uuid.uuid4().hex, request_id=uuid.uuid4().hex, revision=1,
                            geometry_version="eval-upright-v2", image_jpeg=base64.b64encode(data).decode(),
                            image_width=width, image_height=height, image_orientation="upright", mirrored=False,
                            selection_source="object" if whole_object else "region",
                            selection_scope="whole" if whole_object else "part",
                            reference_zoom=1, zoom_range=[1, 3], photo_aspect=width / height,
                            render_capabilities=RENDER_CAPABILITIES)
                reply = issue(backend.rstrip("/") + "/v1/composition", body)
        except (RuntimeError, OSError, ValueError) as exc:
            reply = {"error": str(exc), "elapsed_ms": round(1000 * (time.monotonic() - start))}
        write(dest, reply)
        print(row["id"], method, reply.get("decision", reply.get("error")), flush=True)


def valid(rect):
    return (isinstance(rect, list) and len(rect) == 4 and
            all(type(n) in (int, float) and math.isfinite(n) and 0 <= n <= 1 for n in rect) and
            rect[0] < rect[2] and rect[1] < rect[3])


def render(rows, output):
    legacy = output / "legacy.jsonl"
    baselines = {r["id"]: r for r in map(json.loads, legacy.read_text().splitlines())} if legacy.is_file() else {}
    panels = output / "comparison"
    panels.mkdir(parents=True, exist_ok=True)
    for row in rows:
        id = row["id"]
        with Image.open(SAMPLES / (id + ".jpg")) as frame:
            entries = [("Reference", [0, 0, 1, 1])]
            z = baselines.get(id, {}).get("target_zoom")
            margin = (1 - 1 / z) / 2 if z else None
            entries.append(("Legacy B  " + (f"{z:.2f}x" if z else "unavailable"),
                            [margin, margin, 1-margin, 1-margin] if z else None))
            for key in ("direct", "plan"):
                path = output / key / (id + ".json")
                reply = json.loads(path.read_text()) if path.is_file() else {}
                rect = reply.get("crop_rect")
                label = reply.get("decision", "unavailable")
                if valid(rect) and abs((rect[2]-rect[0]) - (rect[3]-rect[1])) > .002:
                    label += " (aspect mismatch)"
                entries.append((f"{key.capitalize()}  {label}", rect))
            panel = Image.new("RGB", (4 * 322, 290), "#242424")
            draw = ImageDraw.Draw(panel)
            for index, (label, rect) in enumerate(entries):
                x = index * 322
                if valid(rect):
                    pixels = tuple(frame.size[i % 2] * n for i, n in enumerate(rect))
                    photo = ImageOps.contain(frame.crop(pixels), (314, 252), Image.Resampling.LANCZOS)
                    panel.paste(photo, (x + (322 - photo.width)//2, (252 - photo.height)//2))
                draw.text((x+5, 255), label, fill="white")
            draw.text((5, 274), id, fill="#cccccc")
            panel.save(panels / (id + ".jpg"), quality=90)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--mode", choices=["both", "direct", "plan", "render"], default="both")
    p.add_argument("--backend", default="http://127.0.0.1:8787")
    p.add_argument("--output", type=Path, default=Path("artifacts/cloud-eval"))
    p.add_argument("--workers", type=int, default=2)
    args = p.parse_args()
    rows = json.loads((SAMPLES / "manifest.json").read_text())
    if args.mode != "render":
        with ThreadPoolExecutor(args.workers) as pool:
            list(pool.map(lambda r: run_case(r, args.output, args.backend, args.mode), rows))
    render(rows, args.output)


if __name__ == "__main__":
    main()
