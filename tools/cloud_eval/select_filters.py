"""Submit actual device-rendered static candidate JPEGs, or re-evaluate saved pixels in the filter stage."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import time

from server.filters import FilterContext, blind_order, recommend
from server.qwen import QwenClient
from server.validation import ModelError
from .compare import LEGACY_CAPABILITIES, RENDER_CAPABILITIES, SAMPLES, issue, write


def replay_stage(body, context=None):
    """Call the production ranking stage directly; no running server or live plan cache is needed."""
    start = time.monotonic()
    client = QwenClient()
    stages = []

    def call(name, prompt, images):
        then = time.monotonic()
        try:
            return client.complete(prompt, images)
        finally:
            stages.append({"stage": name, "elapsed_ms": round(1000 * (time.monotonic() - then))})

    try:
        result = recommend(body, call, context)
    except (ModelError, ValueError) as exc:
        result = {"error": str(exc)}
    ids = {key: body[key] for key in ("plan_id", "subject_id", "reference_frame_id", "geometry_version", "frame_id")}
    return {**ids, **result, "metrics": {"stages": stages, "calls": len(stages),
                                        "elapsed_ms": round(1000 * (time.monotonic() - start))}}


def select(row, root, backend, replay_rendered=False, destination=None):
    scene = row["id"]
    plan = json.loads((root / "plan" / (scene + ".json")).read_text())
    if plan.get("decision") not in ("keep", "refine") or not plan.get("crop_rect"):
        return
    destination = destination or (root / ("filters-blind" if replay_rendered else "filters"))
    path = destination / (scene + ".json")
    if path.exists():
        return
    folder = root / "trials" / scene
    candidates = json.loads((folder / "options.json").read_text())
    checksums = {}
    for trial in candidates:
        frame = (folder / (trial["candidate_id"] + ".jpg")).read_bytes()
        checksums[trial["candidate_id"]] = hashlib.sha256(frame).hexdigest()
        trial["image_jpeg"] = base64.b64encode(frame).decode()
    body = {key: plan[key] for key in ("plan_id", "subject_id", "reference_frame_id", "geometry_version")}
    body.update(frame_id="static-render-" + plan["plan_id"], candidates=candidates)
    context = None
    if "session_id" in plan:
        frame_path = folder / "frame.json"
        if not frame_path.is_file():
            raise ValueError("versioned filter replay requires Android frame.json from the matching build")
        body.update(json.loads(frame_path.read_text()))
        body.update(session_id=plan["session_id"], revision=plan["revision"],
                    request_id="static-filter-" + plan["plan_id"])
        capabilities = (LEGACY_CAPABILITIES if body["renderer_version"] == LEGACY_CAPABILITIES["renderer_version"]
                        else RENDER_CAPABILITIES)
        context = FilterContext(plan["target_zoom"], plan["subject_context"], capabilities, plan["filter_proposals"])
    if replay_rendered:
        reply = replay_stage(body, context)
        reply["rendered_jpeg_sha256"] = checksums
        reply["presentation_order"] = blind_order(body["frame_id"], checksums)
    else:
        reply = issue(backend.rstrip("/") + "/v1/filters", body)
    write(path, reply)
    print(scene, [r["candidate_id"] for r in reply.get("selected", [])], reply.get("error", ""), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path("artifacts/cloud-eval"))
    parser.add_argument("--backend", default="http://127.0.0.1:8787")
    parser.add_argument("--replay-rendered", action="store_true",
                        help="replay only the production ranking stage directly against the provider")
    parser.add_argument("--result-dir", type=Path, help="write per-photo results here, skip files already present")
    args = parser.parse_args()
    with ThreadPoolExecutor(3) as workers:
        list(workers.map(lambda r: select(r, args.output, args.backend, args.replay_rendered, args.result_dir),
                         json.loads((SAMPLES / "manifest.json").read_text())))
